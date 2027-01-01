use std::path::{Path, PathBuf};
use std::sync::Arc;

use serde_json::{Value, json};
use zeron_engine::{EngineCore, HarnessRegistry};
use zeron_proto::{ChatGitCommit, ChatGitStage, ChatGitStatus, GitHistoryPage};
use zeron_rpc::{RpcClient, methods};

fn git(cwd: &Path, args: &[&str]) -> String {
    let output = std::process::Command::new("git")
        .args(["-c", "protocol.file.allow=always"])
        .args(args)
        .current_dir(cwd)
        .output()
        .expect("git spawns");
    assert!(output.status.success(), "git {args:?}: {}", String::from_utf8_lossy(&output.stderr));
    String::from_utf8_lossy(&output.stdout).trim().to_string()
}

fn identify(repo: &Path) {
    git(repo, &["config", "user.name", "Test"]);
    git(repo, &["config", "user.email", "test@example.com"]);
    git(repo, &["config", "commit.gpgsign", "false"]);
}

struct Fixture {
    tmp: tempfile::TempDir,
    core: EngineCore,
    client: RpcClient,
    repo: PathBuf,
}

impl Fixture {
    fn new(commits: bool) -> Self {
        let tmp = tempfile::tempdir().expect("tempdir");
        let repo = tmp.path().join("repo");
        std::fs::create_dir_all(&repo).unwrap();
        git(&repo, &["init", "-b", "main"]);
        identify(&repo);
        if commits {
            std::fs::write(repo.join("a.txt"), "one\n").unwrap();
            std::fs::write(repo.join("b.txt"), "b\n").unwrap();
            git(&repo, &["add", "."]);
            git(&repo, &["commit", "-m", "First"]);
        }
        let data = tmp.path().join("data");
        std::fs::create_dir_all(&data).unwrap();
        let core = EngineCore::assemble(
            &data,
            Arc::new(HarnessRegistry::new()),
            zeron_proto::HarnessId::Mock,
            None,
        )
        .expect("engine assembles");
        let client = zeron_rpc::memory_client(core.rpc_service());
        let fixture = Self { tmp, core, client, repo };
        fixture.chat("chat", &fixture.repo);
        fixture
    }

    fn chat(&self, id: &str, folder: &Path) {
        let space = format!("space-{id}");
        self.core
            .workspace
            .create_space(&space, &self.core.device_id, &folder.to_string_lossy(), None, true)
            .expect("space");
        self.core.workspace.create_chat(id, Some(&space), None, None, None).expect("chat");
    }

    fn with_remote(&self) -> PathBuf {
        let remote = self.tmp.path().join("remote.git");
        git(self.tmp.path(), &["init", "--bare", "-b", "main", "remote.git"]);
        git(&self.repo, &["remote", "add", "origin", &remote.to_string_lossy()]);
        remote
    }

    async fn read(&self, mut params: Value) -> Result<Value, String> {
        params["chatId"] = json!("chat");
        self.client.call(methods::READ_CHAT_GIT, params).await.map_err(|e| e.to_string())
    }

    async fn status(&self) -> ChatGitStatus {
        serde_json::from_value(self.read(json!({ "read": "status" })).await.expect("status")).unwrap()
    }

    async fn history(&self, params: Value) -> GitHistoryPage {
        let mut all = json!({ "read": "history", "limit": 50 });
        all.as_object_mut().unwrap().extend(params.as_object().unwrap().clone());
        serde_json::from_value(self.read(all).await.expect("history")).unwrap()
    }

    async fn run(&self, mut params: Value) -> Result<(), String> {
        params["chatId"] = json!("chat");
        self.client
            .call(methods::RUN_CHAT_GIT, params)
            .await
            .map(drop)
            .map_err(|e| e.to_string())
    }

    fn write(&self, path: &str, text: &str) {
        let full = self.repo.join(path);
        std::fs::create_dir_all(full.parent().unwrap()).unwrap();
        std::fs::write(full, text).unwrap();
    }
}

fn stages(status: &ChatGitStatus) -> Vec<(&str, &str, ChatGitStage)> {
    status.files.iter().map(|f| (f.path.as_str(), f.status.as_str(), f.stage)).collect()
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn files_are_staged_committed_and_amended() {
    let f = Fixture::new(true);
    f.write("a.txt", "one\ntwo\n");
    f.write("dir/new file *.txt", "new\n");
    f.write("dir/new file x.txt", "kept out\n");
    let before = f.status().await;
    assert_eq!(before.branch.as_deref(), Some("main"));
    assert_eq!(
        stages(&before),
        [
            ("a.txt", "modified", ChatGitStage::None),
            ("dir/new file *.txt", "added", ChatGitStage::None),
            ("dir/new file x.txt", "added", ChatGitStage::None),
        ]
    );

    f.run(json!({ "action": "stage", "paths": ["a.txt", "dir/new file *.txt"] })).await.unwrap();
    assert_eq!(
        stages(&f.status().await),
        [
            ("a.txt", "modified", ChatGitStage::All),
            ("dir/new file *.txt", "added", ChatGitStage::All),
            ("dir/new file x.txt", "added", ChatGitStage::None),
        ],
        "a name with a * in it is that file alone"
    );
    f.write("a.txt", "one\ntwo\nthree\n");
    assert_eq!(f.status().await.files[0].stage, ChatGitStage::Some);
    f.run(json!({ "action": "unstage", "paths": ["a.txt"] })).await.unwrap();
    assert_eq!(f.status().await.files[0].stage, ChatGitStage::None);

    f.run(json!({ "action": "commit", "message": "Add a file\n\nWith a body." })).await.unwrap();
    let head = git(&f.repo, &["rev-parse", "HEAD"]);
    let commit: ChatGitCommit =
        serde_json::from_value(f.read(json!({ "read": "commit", "sha": head })).await.unwrap()).unwrap();
    assert_eq!((commit.subject.as_str(), commit.body.as_str()), ("Add a file", "With a body."));
    assert_eq!(commit.parent_shas.len(), 1);

    let refused = f.run(json!({ "action": "commit", "message": "Nothing" })).await.unwrap_err();
    assert!(refused.contains("nothing_staged:"), "{refused}");
    let refused = f.run(json!({ "action": "commit", "message": "  " })).await.unwrap_err();
    assert!(refused.contains("no_message:"), "{refused}");

    f.run(json!({ "action": "stage", "all": true })).await.unwrap();
    f.run(json!({ "action": "commit", "message": "Everything", "amend": true })).await.unwrap();
    assert_eq!(git(&f.repo, &["rev-list", "--count", "HEAD"]), "2");
    assert!(f.status().await.files.is_empty());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn discarding_touches_only_the_named_files() {
    let f = Fixture::new(true);
    f.write("a.txt", "changed\n");
    f.write("b.txt", "changed\n");
    f.write("sub/new.txt", "new\n");
    f.write("staged.txt", "staged\n");
    f.write("intent.txt", "intent\n");
    git(&f.repo, &["add", "staged.txt"]);
    git(&f.repo, &["add", "--intent-to-add", "intent.txt"]);
    f.run(json!({ "action": "discard", "paths": ["a.txt", "sub/new.txt", "staged.txt", "intent.txt"] }))
        .await
        .unwrap();
    assert_eq!(std::fs::read_to_string(f.repo.join("a.txt")).unwrap(), "one\n");
    assert_eq!(std::fs::read_to_string(f.repo.join("b.txt")).unwrap(), "changed\n");
    assert!(!f.repo.join("sub").exists());
    assert_eq!(stages(&f.status().await), [("b.txt", "modified", ChatGitStage::None)]);

    f.run(json!({ "action": "discard", "paths": ["b.txt"] })).await.unwrap();
    git(&f.repo, &["mv", "a.txt", "moved.txt"]);
    let renamed = f.status().await;
    assert_eq!(renamed.files[0].old_path.as_deref(), Some("a.txt"));
    f.run(json!({ "action": "discard", "paths": ["moved.txt"] })).await.unwrap();
    assert!(f.repo.join("a.txt").exists() && !f.repo.join("moved.txt").exists());
    assert!(f.status().await.files.is_empty());
    assert!(f.run(json!({ "action": "discard", "paths": [] })).await.is_err());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_repository_without_a_commit_works() {
    let f = Fixture::new(false);
    assert!(f.history(json!({})).await.commits.is_empty());
    f.write("first.txt", "1\n");
    f.run(json!({ "action": "stage", "all": true })).await.unwrap();
    assert_eq!(f.status().await.files[0].stage, ChatGitStage::All);
    f.run(json!({ "action": "unstage", "all": true })).await.unwrap();
    assert_eq!(f.status().await.files[0].stage, ChatGitStage::None);
    f.run(json!({ "action": "stage", "paths": ["first.txt"] })).await.unwrap();
    f.run(json!({ "action": "commit", "message": "First" })).await.unwrap();
    assert_eq!(f.history(json!({})).await.commits.len(), 1);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_branch_is_published_pulled_and_refused_when_behind() {
    let f = Fixture::new(true);
    let refused = f.run(json!({ "action": "push" })).await.unwrap_err();
    assert!(refused.contains("no_remote:"), "{refused}");
    let remote = f.with_remote();
    f.run(json!({ "action": "push" })).await.unwrap();
    let published = f.status().await;
    assert_eq!(published.upstream.as_deref(), Some("origin/main"));
    assert_eq!((published.ahead, published.behind), (0, 0));

    let other = f.tmp.path().join("other");
    git(f.tmp.path(), &["clone", &remote.to_string_lossy(), "other"]);
    identify(&other);
    std::fs::write(other.join("theirs.txt"), "theirs\n").unwrap();
    git(&other, &["add", "."]);
    git(&other, &["commit", "-m", "Theirs"]);
    git(&other, &["push"]);

    f.write("a.txt", "mine\n");
    f.run(json!({ "action": "stage", "all": true })).await.unwrap();
    f.run(json!({ "action": "commit", "message": "Mine" })).await.unwrap();
    let refused = f.run(json!({ "action": "push" })).await.unwrap_err();
    assert!(refused.contains("rejected:"), "{refused}");
    f.run(json!({ "action": "fetch" })).await.unwrap();
    let behind = f.status().await;
    assert_eq!((behind.ahead, behind.behind), (1, 1));
    f.run(json!({ "action": "pull" })).await.unwrap();
    f.run(json!({ "action": "push" })).await.unwrap();
    assert_eq!(f.status().await.ahead, 0);

    git(&other, &["pull"]);
    std::fs::write(other.join("a.txt"), "their line\n").unwrap();
    git(&other, &["commit", "-am", "Conflict"]);
    git(&other, &["push"]);
    f.write("a.txt", "my line\n");
    f.run(json!({ "action": "stage", "all": true })).await.unwrap();
    f.run(json!({ "action": "commit", "message": "My line" })).await.unwrap();
    let refused = f.run(json!({ "action": "pull" })).await.unwrap_err();
    assert!(refused.contains("pull_conflicts:"), "{refused}");
    let after = f.status().await;
    assert_eq!((after.unfinished, after.files.len()), (None, 0), "a pull that conflicts leaves nothing behind");
    assert_eq!(std::fs::read_to_string(f.repo.join("a.txt")).unwrap(), "my line\n");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn history_pages_searches_and_keeps_to_the_branch() {
    let f = Fixture::new(true);
    for n in 2..=5 {
        git(&f.repo, &["commit", "--allow-empty", "-m", &format!("Commit {n} [x]")]);
    }
    git(&f.repo, &["branch", "elsewhere", "HEAD~1"]);
    git(&f.repo, &["switch", "-q", "elsewhere"]);
    git(&f.repo, &["commit", "--allow-empty", "-m", "Elsewhere"]);
    git(&f.repo, &["switch", "-q", "main"]);

    let page = f.history(json!({ "limit": 2 })).await;
    assert_eq!(page.commits.iter().map(|c| c.subject.as_str()).collect::<Vec<_>>(), ["Commit 5 [x]", "Commit 4 [x]"]);
    assert_eq!(page.commits[0].refs[0].label, "main");
    let next = f.history(json!({ "limit": 2, "cursor": page.next_cursor.unwrap() })).await;
    assert_eq!(next.commits[0].subject, "Commit 3 [x]");
    let last = f.history(json!({ "limit": 2, "cursor": next.next_cursor.unwrap() })).await;
    assert_eq!((last.commits.len(), last.next_cursor), (1, None));

    assert_eq!(f.history(json!({})).await.commits.len(), 5);
    assert_eq!(f.history(json!({ "allBranches": true })).await.commits.len(), 6);
    let found = f.history(json!({ "query": "commit 3 [X]" })).await;
    assert_eq!(found.commits.len(), 1, "a query is words, not a pattern");

    let start = &next.commits[0].sha;
    f.run(json!({ "action": "createBranch", "name": "from/three", "start": start })).await.unwrap();
    assert_eq!(f.status().await.branch.as_deref(), Some("from/three"));
    for name in ["--force", "a b", ""] {
        let refused = f.run(json!({ "action": "createBranch", "name": name, "start": start })).await.unwrap_err();
        assert!(refused.contains("bad_name:"), "{refused}");
    }
    let refused = f.read(json!({ "read": "commit", "sha": "--output=x" })).await.unwrap_err();
    assert!(refused.contains("bad_ref:"), "{refused}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn the_revision_follows_an_edit_to_a_file_already_changed() {
    let f = Fixture::new(true);
    f.write("a.txt", "two\n");
    let first = f.status().await.revision;
    assert_eq!(first, f.status().await.revision);
    f.write("a.txt", "three\n");
    assert_ne!(first, f.status().await.revision);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_chat_outside_a_repository_says_so() {
    let f = Fixture::new(true);
    let plain = f.tmp.path().join("plain");
    std::fs::create_dir_all(&plain).unwrap();
    f.chat("plain-chat", &plain);
    let call = |chat: &'static str| f.client.call(methods::READ_CHAT_GIT, json!({ "chatId": chat, "read": "status" }));
    let refused = call("plain-chat").await.unwrap_err().to_string();
    assert!(refused.contains("not_a_repo:"), "{refused}");
    assert!(call("nobody").await.is_err());
}
