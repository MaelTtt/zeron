use std::time::Duration;

use chrono::{DateTime, SecondsFormat, Utc};
use serde_json::Value;
use zeron_proto::{
    ChatGitAction, ChatGitCommit, ChatGitFile, ChatGitRead, ChatGitStage, ChatGitStatus,
    CheckoutDiff, DiffFileSummary, GitHistoryCommit, GitHistoryPage, GitHistoryRef,
    GitHistoryRefKind,
};

use super::DemoHost;
use crate::error::{ClientError, Result};
use crate::git::DiffScope;
use crate::lock;

const ROOT: &str = "/Users/dev/zeron";

struct Sample {
    path: &'static str,
    old_path: Option<&'static str>,
    status: &'static str,
    patch: &'static str,
}

const SAMPLES: &[Sample] = &[
    Sample {
        path: "crates/veil/src/fade.rs",
        old_path: None,
        status: "modified",
        patch: "diff --git a/crates/veil/src/fade.rs b/crates/veil/src/fade.rs
--- a/crates/veil/src/fade.rs
+++ b/crates/veil/src/fade.rs
@@ -12,11 +12,14 @@ impl Veil {
     /// How much of a line shows `elapsed` after it arrived.
     pub fn opacity(&self, elapsed: Duration) -> f32 {
-        let t = elapsed.as_secs_f32() / self.length;
-        t.clamp(0.0, 1.0)
+        if self.reduced_motion {
+            return 1.0;
+        }
+        let t = (elapsed.as_secs_f32() / self.length).clamp(0.0, 1.0);
+        ease_out(t)
     }
 
-    pub fn done(&self) -> bool {
-        self.length == 0.0
+    pub fn done(&self, elapsed: Duration) -> bool {
+        elapsed.as_secs_f32() >= self.length
     }
 }
@@ -41,3 +44,7 @@ impl Default for Veil {
     }
 }
+
+fn ease_out(t: f32) -> f32 {
+    1.0 - (1.0 - t).powi(3)
+}
",
    },
    Sample {
        path: "crates/veil/src/lib.rs",
        old_path: None,
        status: "modified",
        patch: "diff --git a/crates/veil/src/lib.rs b/crates/veil/src/lib.rs
--- a/crates/veil/src/lib.rs
+++ b/crates/veil/src/lib.rs
@@ -1,4 +1,5 @@
 mod fade;
+mod motion;
 
 pub use fade::Veil;
 pub const DEFAULT_LENGTH: f32 = 0.42;
",
    },
    Sample {
        path: "crates/veil/src/motion.rs",
        old_path: None,
        status: "added",
        patch: "diff --git a/crates/veil/src/motion.rs b/crates/veil/src/motion.rs
new file mode 100644
--- /dev/null
+++ b/crates/veil/src/motion.rs
@@ -0,0 +1,6 @@
+/// Whether the person asked their system for less motion.
+pub fn reduced() -> bool {
+    std::env::var(\"ZERON_REDUCED_MOTION\").is_ok_and(|value| value == \"1\")
+}
+
+pub const STEP_MS: u32 = 16;
",
    },
    Sample {
        path: "apps/desktop/src/transcript.ts",
        old_path: Some("apps/desktop/src/messages.ts"),
        status: "renamed",
        patch: "diff --git a/apps/desktop/src/messages.ts b/apps/desktop/src/transcript.ts
similarity index 92%
rename from apps/desktop/src/messages.ts
rename to apps/desktop/src/transcript.ts
--- a/apps/desktop/src/messages.ts
+++ b/apps/desktop/src/transcript.ts
@@ -3,5 +3,5 @@ import { Veil } from \"./veil\";
 
 export function reveal(line: Line): void {
-  line.style.opacity = \"1\";
+  new Veil(line).play();
 }
",
    },
    Sample {
        path: "docs/fading.md",
        old_path: None,
        status: "deleted",
        patch: "diff --git a/docs/fading.md b/docs/fading.md
deleted file mode 100644
--- a/docs/fading.md
+++ /dev/null
@@ -1,2 +0,0 @@
-# Fading
-Lines used to appear at once.
",
    },
];

struct Change {
    sample: &'static Sample,
    staged: bool,
}

pub(super) struct DemoRepo {
    branch: String,
    changes: Vec<Change>,
    commits: Vec<GitHistoryCommit>,
    bodies: Vec<(String, String)>,
    ahead: u32,
    made: u32,
}

fn stamp(at: DateTime<Utc>) -> String {
    at.to_rfc3339_opts(SecondsFormat::Secs, true)
}

fn sha(seed: u32) -> String {
    format!("{:08x}", seed.wrapping_mul(0x9e37_79b1).rotate_left(7)).repeat(5)
}

fn mark(kind: GitHistoryRefKind, label: &str) -> GitHistoryRef {
    GitHistoryRef { kind, label: label.to_owned() }
}

impl DemoRepo {
    fn new(branch: &str) -> Self {
        // Each line: seed, parents, subject, author, hours ago.
        const LOG: &[(u32, &[u32], &str, &str, i64)] = &[
            (12, &[11], "Veil: a line eases in instead of popping", "Dev", 2),
            (11, &[10, 9], "Merge branch 'scroll-pinning'", "Dev", 5),
            (10, &[8], "Composer: keep the draft when a send fails", "Ada Byron", 20),
            (9, &[7], "Scroll stays pinned while the keyboard opens", "Grace Hopper", 26),
            (8, &[7], "Sidebar: one row height everywhere", "Dev", 31),
            (7, &[6], "Transcript: measure tables once", "Ada Byron", 52),
            (6, &[5], "Release 0.3.20", "Dev", 74),
            (5, &[4], "Terminal: bracketed paste", "Grace Hopper", 98),
            (4, &[3], "Attachments go up in parallel", "Dev", 122),
            (3, &[2], "Fix the tool card's colours in light mode", "Ada Byron", 170),
            (2, &[1], "Outbox survives a relaunch", "Dev", 260),
            (1, &[], "First commit", "Dev", 700),
        ];
        let now = Utc::now();
        let commits = LOG
            .iter()
            .map(|(seed, parents, subject, author, hours)| GitHistoryCommit {
                sha: sha(*seed),
                parent_shas: parents.iter().map(|parent| sha(*parent)).collect(),
                subject: (*subject).to_owned(),
                author_name: (*author).to_owned(),
                author_email: format!("{}@zeron.sh", author.to_lowercase().replace(' ', ".")),
                authored_at: stamp(now - chrono::Duration::hours(*hours)),
                refs: match seed {
                    12 => vec![mark(GitHistoryRefKind::Branch, branch)],
                    10 => vec![
                        mark(GitHistoryRefKind::Branch, "main"),
                        mark(GitHistoryRefKind::Remote, "origin/main"),
                    ],
                    6 => vec![mark(GitHistoryRefKind::Tag, "v0.3.20")],
                    _ => Vec::new(),
                },
            })
            .collect();
        Self {
            branch: branch.to_owned(),
            changes: SAMPLES
                .iter()
                .enumerate()
                .map(|(i, sample)| Change { sample, staged: i < 2 })
                .collect(),
            commits,
            bodies: vec![(
                sha(12),
                "New lines fade over 420 ms with a cubic ease.\n\nPeople who ask their system \
                 for less motion see them at once."
                    .to_owned(),
            )],
            ahead: 2,
            made: 100,
        }
    }

    fn status(&self) -> ChatGitStatus {
        let staged: Vec<bool> = self.changes.iter().map(|change| change.staged).collect();
        ChatGitStatus {
            root: ROOT.to_owned(),
            revision: format!("{}-{}-{staged:?}-{}", self.branch, self.commits.len(), self.ahead),
            branch: Some(self.branch.clone()),
            head_sha: self.commits.first().map(|commit| commit.sha.clone()),
            upstream: Some(format!("origin/{}", self.branch)),
            ahead: self.ahead,
            behind: 0,
            base: Some("origin/main".to_owned()),
            base_ahead: self.ahead + 1,
            base_behind: 0,
            remote: Some("origin".to_owned()),
            unfinished: None,
            files: self
                .changes
                .iter()
                .map(|change| ChatGitFile {
                    path: change.sample.path.to_owned(),
                    old_path: change.sample.old_path.map(str::to_owned),
                    status: change.sample.status.to_owned(),
                    stage: if change.staged { ChatGitStage::All } else { ChatGitStage::None },
                })
                .collect(),
        }
    }

    fn history(&self, query: &str, cursor: usize, limit: usize) -> GitHistoryPage {
        let query = query.trim().to_lowercase();
        let found: Vec<&GitHistoryCommit> = self
            .commits
            .iter()
            .filter(|commit| commit.subject.to_lowercase().contains(&query))
            .collect();
        GitHistoryPage {
            commits: found.iter().skip(cursor).take(limit).map(|commit| (*commit).clone()).collect(),
            branch_tips: Vec::new(),
            head_sha: self.commits.first().map(|commit| commit.sha.clone()),
            next_cursor: (found.len() > cursor + limit).then_some(cursor + limit),
            total_count: None,
            head_commit_count: None,
            comparison: None,
        }
    }

    fn commit(&self, id: &str) -> Result<ChatGitCommit> {
        let commit = self
            .commits
            .iter()
            .find(|commit| commit.sha.starts_with(id))
            .ok_or_else(|| ClientError::HostError("bad_ref: no such commit".into()))?;
        let body = self.bodies.iter().find(|(sha, _)| *sha == commit.sha);
        Ok(ChatGitCommit {
            sha: commit.sha.clone(),
            parent_shas: commit.parent_shas.clone(),
            subject: commit.subject.clone(),
            body: body.map(|(_, body)| body.clone()).unwrap_or_default(),
            author_name: commit.author_name.clone(),
            author_email: commit.author_email.clone(),
            authored_at: commit.authored_at.clone(),
            committer_name: commit.author_name.clone(),
        })
    }

    fn mark(&mut self, paths: &[String], all: bool, staged: bool) {
        for change in &mut self.changes {
            if all || paths.iter().any(|path| path == change.sample.path) {
                change.staged = staged;
            }
        }
    }

    fn run(&mut self, action: ChatGitAction) -> Result<()> {
        match action {
            ChatGitAction::Stage { paths, all } => self.mark(&paths, all, true),
            ChatGitAction::Unstage { paths, all } => self.mark(&paths, all, false),
            ChatGitAction::Discard { paths } => {
                self.changes.retain(|change| !paths.iter().any(|path| path == change.sample.path));
            }
            ChatGitAction::Commit { message, amend } => {
                let (subject, body) = message.split_once('\n').unwrap_or((&message, ""));
                if subject.trim().is_empty() {
                    return Err(ClientError::HostError("no_message: no message".into()));
                }
                if !amend && !self.changes.iter().any(|change| change.staged) {
                    return Err(ClientError::HostError("nothing_staged: nothing staged".into()));
                }
                self.changes.retain(|change| !change.staged);
                self.made += 1;
                let tip = if amend { self.commits.remove(0) } else { self.commits[0].clone() };
                let parents = if amend { tip.parent_shas } else { vec![tip.sha] };
                for commit in &mut self.commits {
                    commit.refs.retain(|mark| mark.label != self.branch);
                }
                let id = sha(self.made);
                self.bodies.push((id.clone(), body.trim().to_owned()));
                self.commits.insert(0, GitHistoryCommit {
                    sha: id,
                    parent_shas: parents,
                    subject: subject.trim().to_owned(),
                    author_name: "Dev".to_owned(),
                    author_email: "dev@zeron.sh".to_owned(),
                    authored_at: stamp(Utc::now()),
                    refs: vec![mark(GitHistoryRefKind::Branch, &self.branch)],
                });
                self.ahead += u32::from(!amend);
            }
            ChatGitAction::Push => self.ahead = 0,
            ChatGitAction::Pull | ChatGitAction::Fetch => {}
            ChatGitAction::CreateBranch { name, start } => {
                let tip = self
                    .commits
                    .iter_mut()
                    .find(|commit| commit.sha.starts_with(&start))
                    .ok_or_else(|| ClientError::HostError("bad_ref: no such commit".into()))?;
                tip.refs.push(mark(GitHistoryRefKind::Branch, &name));
                self.branch = name;
            }
        }
        Ok(())
    }
}

fn counted(sample: &Sample) -> DiffFileSummary {
    let lines = |mark: char, header: &str| {
        let count = sample.patch.lines().filter(|l| l.starts_with(mark) && !l.starts_with(header)).count();
        u32::try_from(count).unwrap_or(u32::MAX)
    };
    DiffFileSummary {
        path: sample.path.to_owned(),
        old_path: sample.old_path.map(str::to_owned),
        status: sample.status.to_owned(),
        additions: lines('+', "+++"),
        deletions: lines('-', "---"),
        binary: false,
    }
}

impl DemoHost {
    async fn in_repo<T>(&self, chat_id: &str, run: impl FnOnce(&mut DemoRepo) -> T) -> T {
        tokio::time::sleep(Duration::from_millis(160)).await;
        let branch = self
            .client
            .upgrade()
            .and_then(|client| client.workspace.chat(chat_id))
            .and_then(|chat| chat.branch.clone())
            .unwrap_or_else(|| "main".to_owned());
        run(lock(&self.repos)
            .entry(chat_id.to_owned())
            .or_insert_with(|| DemoRepo::new(&branch)))
    }

    pub(crate) async fn read_git(&self, chat_id: &str, read: ChatGitRead) -> Result<Value> {
        self.in_repo(chat_id, |repo| {
            match read {
                ChatGitRead::Status => serde_json::to_value(repo.status()),
                ChatGitRead::History { query, cursor, limit, .. } => {
                    serde_json::to_value(repo.history(&query, cursor, limit))
                }
                ChatGitRead::Commit { sha } => serde_json::to_value(repo.commit(&sha)?),
            }
            .map_err(|e| ClientError::Internal(e.to_string()))
        })
        .await
    }

    pub(crate) async fn run_git(&self, chat_id: &str, action: ChatGitAction) -> Result<()> {
        self.in_repo(chat_id, |repo| repo.run(action)).await
    }

    pub(crate) async fn git_diff(&self, chat_id: &str, scope: &DiffScope) -> Result<CheckoutDiff> {
        let samples: Vec<&Sample> = self
            .in_repo(chat_id, |repo| match scope {
                DiffScope::Working => repo.changes.iter().map(|change| change.sample).collect(),
                DiffScope::Branch { .. } => SAMPLES.iter().collect(),
                DiffScope::Turn => SAMPLES.iter().take(3).collect(),
                DiffScope::Commit { .. } => SAMPLES.iter().take(2).collect(),
            })
            .await;
        let files: Vec<DiffFileSummary> = samples.iter().map(|sample| counted(sample)).collect();
        let patch: String = samples.iter().map(|sample| sample.patch).collect();
        Ok(CheckoutDiff {
            checkout_id: "demo".to_owned(),
            device_id: String::new(),
            cwd: ROOT.to_owned(),
            additions: files.iter().map(|file| file.additions).sum(),
            deletions: files.iter().map(|file| file.deletions).sum(),
            truncated: false,
            checksum: format!("{scope:?}-{}", patch.len()),
            updated_at: Utc::now(),
            patch,
            files,
        })
    }
}
