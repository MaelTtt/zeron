use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use async_trait::async_trait;
use futures::StreamExt;
use futures::stream::BoxStream;
use serde_json::{Value, json};

use zeron_doc::SessionCommandPayload;
use zeron_engine::{EngineCore, HarnessRegistry};
use zeron_harness::{Harness, HarnessError, RunControls};
use zeron_proto::{
    AgentEvent, DoneStatus, HarnessId, Model, ReasoningLevel, RunRequest, SessionStatus,
    SteeringMode,
};
use zeron_rpc::methods;

const CHAT: &str = "chat-rewind";

/// Each turn writes `work.txt` and a file of its own. A prompt of "hang" never ends.
struct Editor {
    runs: Arc<Mutex<Vec<RunRequest>>>,
}

#[async_trait]
impl Harness for Editor {
    fn id(&self) -> HarnessId {
        HarnessId::Mock
    }
    fn display_name(&self) -> &str {
        "Editor"
    }
    fn supports_steering(&self) -> bool {
        false
    }
    fn steering_mode(&self) -> SteeringMode {
        SteeringMode::TurnBoundary
    }
    fn reasoning_levels(&self) -> &[ReasoningLevel] {
        &[ReasoningLevel::Medium]
    }
    async fn models(&self) -> Result<Vec<Model>, HarnessError> {
        Ok(vec![])
    }
    async fn run(
        &self,
        request: RunRequest,
        controls: RunControls,
    ) -> Result<BoxStream<'static, Result<AgentEvent, HarnessError>>, HarnessError> {
        let n = {
            let mut runs = self.runs.lock().unwrap();
            runs.push(request.clone());
            runs.len()
        };
        let session = request.resume.clone().unwrap_or_else(|| format!("hs-{n}"));
        let started = AgentEvent::SessionStarted {
            harness: HarnessId::Mock,
            model: "mock-1".into(),
            tools: vec![],
            cwd: request.cwd.clone(),
            session_id: session.clone(),
            assistant_message_id: format!("a-{n}"),
        };
        let work = async move {
            if request.prompt == "hang" {
                controls.interrupt.cancelled().await;
                return vec![Ok(AgentEvent::Done {
                    status: DoneStatus::Interrupted,
                    result: None,
                    error: None,
                    session_id: None,
                })];
            }
            tokio::time::sleep(Duration::from_millis(500)).await;
            let cwd = Path::new(&request.cwd);
            if cwd.join(".git").exists() {
                std::fs::write(cwd.join("work.txt"), format!("turn {n}")).unwrap();
                std::fs::create_dir_all(cwd.join("made")).unwrap();
                std::fs::write(cwd.join(format!("made/{n}.txt")), "new").unwrap();
                let _ = std::fs::remove_file(cwd.join("doomed.txt"));
            }
            vec![
                Ok(AgentEvent::TextDelta { text: format!("answer {n}") }),
                Ok(AgentEvent::Done {
                    status: DoneStatus::Completed,
                    result: None,
                    error: None,
                    session_id: Some(session),
                }),
            ]
        };
        Ok(futures::stream::iter([Ok(started)])
            .chain(futures::stream::once(work).flat_map(futures::stream::iter))
            .boxed())
    }
}

fn assemble(data: &Path, runs: &Arc<Mutex<Vec<RunRequest>>>) -> EngineCore {
    let registry = HarnessRegistry::new();
    registry.register(Arc::new(Editor { runs: runs.clone() }));
    let core = EngineCore::assemble(data, Arc::new(registry), HarnessId::Mock, None).unwrap();
    core.sessions.set_ipc_port(27697);
    core
}

fn git(cwd: &Path, args: &[&str]) {
    let done = std::process::Command::new("git")
        .arg("-C")
        .arg(cwd)
        .args(["-c", "user.name=t", "-c", "user.email=t@t"])
        .args(args)
        .output()
        .unwrap();
    assert!(done.status.success(), "{}", String::from_utf8_lossy(&done.stderr));
}

fn repo() -> tempfile::TempDir {
    let dir = tempfile::tempdir().unwrap();
    git(dir.path(), &["init", "-q"]);
    std::fs::write(dir.path().join("work.txt"), "start").unwrap();
    std::fs::write(dir.path().join("doomed.txt"), "keep me").unwrap();
    std::fs::write(dir.path().join(".gitignore"), "*.log\n").unwrap();
    git(dir.path(), &["add", "-A"]);
    git(dir.path(), &["commit", "-qm", "start"]);
    dir
}

fn open_chat(core: &EngineCore, cwd: &Path) {
    core.workspace
        .create_chat(CHAT, None, Some(&core.device_id), None, Some(cwd.to_str().unwrap().into()))
        .unwrap();
    core.workspace.rename_chat(CHAT, "Titled").unwrap();
}

fn send(core: &EngineCore, cwd: &Path, id: &str, prompt: &str) {
    let request: RunRequest = serde_json::from_value(json!({
        "prompt": prompt, "model": null, "reasoning": null, "cwd": cwd,
        "sandbox": "workspace-write", "resume": null,
    }))
    .unwrap();
    core.doc_host
        .queue_command(CHAT, SessionCommandPayload::Run { request, message_id: id.into() })
        .unwrap();
}

async fn until(what: &str, mut done: impl FnMut() -> bool) {
    for _ in 0..1000 {
        if done() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("timed out waiting for {what}");
}

fn transcript(core: &EngineCore) -> Vec<String> {
    let handle = core.doc_host.open(CHAT).unwrap();
    let entries = handle.doc().read_entries().unwrap();
    entries
        .iter()
        .flat_map(|entry| &entry.parts)
        .filter_map(|part| match part {
            zeron_doc::MessagePart::Text { text, .. } => Some(text.clone()),
            _ => None,
        })
        .collect()
}

async fn turn(core: &EngineCore, cwd: &Path, id: &str, prompt: &str, runs: &Arc<Mutex<Vec<RunRequest>>>) {
    let n = runs.lock().unwrap().len() + 1;
    send(core, cwd, id, prompt);
    until(&format!("the answer to {prompt}"), || {
        transcript(core).contains(&format!("answer {n}"))
            && core.sessions.session_status(CHAT).is_some_and(|s| s.status == SessionStatus::Idle)
            && !core.sessions.turn_in_flight(CHAT)
    })
    .await;
}

async fn call(core: &EngineCore, method: &str, params: Value) -> Result<Value, String> {
    zeron_rpc::memory_client(core.rpc_service())
        .call(method, params)
        .await
        .map_err(|e| e.to_string())
}

fn read(cwd: &Path, name: &str) -> Option<String> {
    std::fs::read_to_string(cwd.join(name)).ok()
}

#[tokio::test]
async fn going_back_drops_later_messages_restores_files_and_starts_a_session_with_what_is_kept() {
    let (data, repo) = (tempfile::tempdir().unwrap(), repo());
    let cwd = repo.path();
    let runs = Arc::new(Mutex::new(Vec::new()));
    let core = assemble(data.path(), &runs);
    open_chat(&core, cwd);
    turn(&core, cwd, "u1", "first thing", &runs).await;
    std::fs::write(cwd.join("doomed.txt"), "mine, not committed").unwrap();
    turn(&core, cwd, "u2", "second thing", &runs).await;
    turn(&core, cwd, "u3", "third thing", &runs).await;
    std::fs::write(cwd.join("debug.log"), "ignored").unwrap();

    let seen = call(&core, methods::PREVIEW_REWIND, json!({ "chatId": CHAT, "messageId": "u2" })).await.unwrap();
    assert_eq!(seen["text"], "second thing");
    assert_eq!(seen["messages"], 4);
    assert_eq!(seen["workingBeside"], Value::Null);
    assert_eq!(
        seen["files"]["files"],
        json!([
            { "path": "doomed.txt", "change": "bring" },
            { "path": "made/2.txt", "change": "remove" },
            { "path": "made/3.txt", "change": "remove" },
            { "path": "work.txt", "change": "revert" },
        ])
    );
    assert_eq!(read(cwd, "work.txt").unwrap(), "turn 3", "looking changes nothing");

    let state = seen["files"]["state"].clone();
    std::fs::write(cwd.join("late.txt"), "made after looking").unwrap();
    let params = |state: &Value| json!({ "chatId": CHAT, "messageId": "u2", "restoreFrom": state });
    let refused = call(&core, methods::REWIND_CHAT, params(&state)).await.unwrap_err();
    assert!(refused.contains("files changed since you looked"), "{refused}");
    assert_eq!(transcript(&core).len(), 6, "a refused restore leaves the chat whole");

    std::fs::remove_file(cwd.join("late.txt")).unwrap();
    let done = call(&core, methods::REWIND_CHAT, params(&state)).await.unwrap();
    assert_eq!(done["text"], "second thing");
    assert_eq!(done["files"], json!({ "restored": 4, "left": [] }));
    assert_eq!(read(cwd, "work.txt").unwrap(), "turn 1");
    assert_eq!(read(cwd, "doomed.txt").unwrap(), "mine, not committed");
    assert_eq!(read(cwd, "made/1.txt").unwrap(), "new");
    assert!(read(cwd, "made/2.txt").is_none() && read(cwd, "made/3.txt").is_none());
    assert_eq!(read(cwd, "debug.log").unwrap(), "ignored");
    assert_eq!(transcript(&core), ["first thing", "answer 1"]);

    turn(&core, cwd, "u2b", "second thing, better", &runs).await;
    {
        let runs = runs.lock().unwrap();
        let after = runs.last().unwrap();
        assert_eq!(after.resume, None, "the old session still knows what was removed");
        assert!(after.prompt.contains("first thing") && after.prompt.contains("answer 1"));
        assert!(after.prompt.ends_with("second thing, better"));
        assert!(!after.prompt.contains("third thing"));
    }
    turn(&core, cwd, "u4", "fourth thing", &runs).await;
    let last = runs.lock().unwrap().last().unwrap().clone();
    assert_eq!(last.resume.as_deref(), Some("hs-4"));
    assert_eq!(last.prompt, "fourth thing", "the kept messages are given once");
}

#[tokio::test]
async fn going_back_to_the_first_message_survives_a_restart() {
    let (data, cwd) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let runs = Arc::new(Mutex::new(Vec::new()));
    let core = assemble(data.path(), &runs);
    open_chat(&core, cwd.path());
    turn(&core, cwd.path(), "u1", "first thing", &runs).await;
    turn(&core, cwd.path(), "u2", "second thing", &runs).await;

    let point = json!({ "chatId": CHAT, "messageId": "u1" });
    let seen = call(&core, methods::PREVIEW_REWIND, point.clone()).await.unwrap();
    assert_eq!(seen["files"], Value::Null, "not a git folder");
    call(&core, methods::REWIND_CHAT, point.clone()).await.unwrap();
    assert!(transcript(&core).is_empty());
    assert!(call(&core, methods::REWIND_CHAT, point).await.is_err(), "the message is gone");
    core.shutdown().await;
    drop(core);

    let core = assemble(data.path(), &runs);
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert!(transcript(&core).is_empty());
    turn(&core, cwd.path(), "u3", "anew", &runs).await;
    let last = runs.lock().unwrap().last().unwrap().clone();
    assert_eq!((last.resume, last.prompt.as_str()), (None, "anew"));
}

#[tokio::test]
async fn a_chat_at_work_is_not_taken_back() {
    let (data, cwd) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let runs = Arc::new(Mutex::new(Vec::new()));
    let core = assemble(data.path(), &runs);
    open_chat(&core, cwd.path());
    turn(&core, cwd.path(), "u1", "first thing", &runs).await;
    send(&core, cwd.path(), "u2", "hang");
    until("the second turn", || runs.lock().unwrap().len() == 2).await;
    let point = json!({ "chatId": CHAT, "messageId": "u1" });
    let refused = call(&core, methods::REWIND_CHAT, point.clone()).await.unwrap_err();
    assert!(refused.contains("Stop this chat"), "{refused}");
    core.sessions.stop_turn(CHAT).await.unwrap();
    call(&core, methods::REWIND_CHAT, point).await.unwrap();
    assert!(transcript(&core).is_empty());
}
