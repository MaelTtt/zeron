use std::sync::{Arc, Mutex};
use std::time::Duration;

use async_trait::async_trait;
use futures::StreamExt;
use futures::stream::BoxStream;

use zeron_doc::SessionCommandPayload;
use zeron_engine::{EngineCore, HarnessRegistry};
use zeron_harness::{Harness, HarnessError, RunControls};
use zeron_proto::{
    AgentEvent, DoneStatus, HarnessId, Model, ReasoningLevel, RunRequest, SessionStatus,
    SteeringMode, WaitingKind,
};

const CHAT: &str = "chat-limit";

struct LimitedOnce {
    prompts: Arc<Mutex<Vec<RunRequest>>>,
}

#[async_trait]
impl Harness for LimitedOnce {
    fn id(&self) -> HarnessId {
        HarnessId::Mock
    }
    fn display_name(&self) -> &str {
        "Limited"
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
        _controls: RunControls,
    ) -> Result<BoxStream<'static, Result<AgentEvent, HarnessError>>, HarnessError> {
        let first = {
            let mut prompts = self.prompts.lock().unwrap();
            prompts.push(request.clone());
            prompts.len() == 1
        };
        let mut events = vec![
            Ok(AgentEvent::SessionStarted {
                harness: HarnessId::Mock,
                model: "mock-1".into(),
                tools: vec![],
                cwd: request.cwd.clone(),
                session_id: "hs-limit".into(),
                assistant_message_id: format!("a-{first}"),
            }),
            Ok(AgentEvent::TextDelta { text: "Started on it.".into() }),
        ];
        if first {
            events.push(Ok(AgentEvent::Error {
                message: "You've hit your session limit · resets 3pm".into(),
            }));
        }
        events.push(Ok(AgentEvent::Done {
            status: if first { DoneStatus::Errored } else { DoneStatus::Completed },
            result: None,
            error: None,
            session_id: Some("hs-limit".into()),
        }));
        Ok(futures::stream::iter(events).boxed())
    }
}

fn assemble(dir: &std::path::Path, prompts: &Arc<Mutex<Vec<RunRequest>>>) -> EngineCore {
    let registry = HarnessRegistry::new();
    registry.register(Arc::new(LimitedOnce { prompts: prompts.clone() }));
    let core = EngineCore::assemble(dir, Arc::new(registry), HarnessId::Mock, None).unwrap();
    core.sessions.set_ipc_port(27698);
    core
}

fn limit_resets_in(core: &EngineCore, minutes: i64) {
    core.sessions.set_limit_lookup(Arc::new(move |_| {
        Box::pin(async move { Some(chrono::Utc::now() + chrono::Duration::minutes(minutes)) })
    }));
}

fn send(core: &EngineCore, prompt: &str, message_id: &str) {
    let request: RunRequest = serde_json::from_value(serde_json::json!({
        "prompt": prompt, "model": null, "reasoning": null, "cwd": "/tmp",
        "sandbox": "workspace-write", "resume": null,
    }))
    .unwrap();
    core.doc_host
        .queue_command(CHAT, SessionCommandPayload::Run { request, message_id: message_id.into() })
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

fn waits(core: &EngineCore) -> bool {
    core.sessions.session_status(CHAT).is_some_and(|session| {
        session.status == SessionStatus::Idle
            && session.waiting.is_some_and(|w| w.on.iter().any(|on| on.kind == WaitingKind::UsageLimit))
    })
}

async fn limited_chat(dir: &std::path::Path, prompts: &Arc<Mutex<Vec<RunRequest>>>) -> EngineCore {
    let core = assemble(dir, prompts);
    limit_resets_in(&core, 60);
    core.workspace.create_space("s", &core.device_id, "/tmp", None, false).unwrap();
    core.workspace.create_chat(CHAT, Some("s"), None, None, None).unwrap();
    core.workspace.rename_chat(CHAT, "Titled").unwrap();
    send(&core, "fix the parser", "u1");
    until("the chat to wait for the reset", || waits(&core)).await;
    core
}

fn marker(dir: &std::path::Path) -> Option<std::path::PathBuf> {
    fn find(dir: &std::path::Path) -> Option<std::path::PathBuf> {
        std::fs::read_dir(dir).ok()?.flatten().find_map(|entry| {
            let path = entry.path();
            if path.is_dir() {
                find(&path)
            } else {
                (path.file_name()? == "chat-limit.limit").then_some(path)
            }
        })
    }
    find(dir)
}

#[tokio::test]
async fn a_limited_chat_continues_after_the_reset_even_past_a_restart() {
    let tmp = tempfile::tempdir().unwrap();
    let prompts = Arc::default();
    limited_chat(tmp.path(), &prompts).await.shutdown().await;

    let path = marker(tmp.path()).expect("the wait is kept on disk");
    let mut wait: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
    wait["at"] = (chrono::Utc::now().timestamp_millis() - 1000).into();
    std::fs::write(&path, wait.to_string()).unwrap();

    let core = assemble(tmp.path(), &prompts);
    until("the chat to continue", || {
        prompts.lock().unwrap().len() == 2
            && core.sessions.session_status(CHAT).is_some_and(|s| s.status == SessionStatus::Idle && s.waiting.is_none())
    })
    .await;
    let again = prompts.lock().unwrap()[1].clone();
    assert_eq!(again.resume.as_deref(), Some("hs-limit"));
    assert!(again.prompt.contains("usage limit") && again.prompt.contains("fix the parser"), "{}", again.prompt);
    assert!(marker(tmp.path()).is_none());
    let users = core.doc_host.open(CHAT).unwrap().doc().read_entries().unwrap();
    assert_eq!(users.iter().filter(|e| e.role == zeron_doc::MessageRole::User).count(), 1);
    core.shutdown().await;
}

#[tokio::test]
async fn stop_waiting_and_a_new_message_both_end_the_wait() {
    let tmp = tempfile::tempdir().unwrap();
    let prompts = Arc::default();
    let core = limited_chat(tmp.path(), &prompts).await;
    assert!(core.sessions.stop_waiting(CHAT));
    assert!(!waits(&core) && marker(tmp.path()).is_none());
    core.shutdown().await;

    let tmp = tempfile::tempdir().unwrap();
    let prompts = Arc::default();
    let core = limited_chat(tmp.path(), &prompts).await;
    send(&core, "never mind, do this", "u2");
    until("the new message to run", || prompts.lock().unwrap().len() == 2).await;
    until("the wait to end", || !waits(&core) && marker(tmp.path()).is_none()).await;
    assert_eq!(prompts.lock().unwrap()[1].prompt, "never mind, do this");
    core.shutdown().await;
}
