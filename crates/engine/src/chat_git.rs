//! Git for a chat's checkout, for devices that can't reach the desktop's own git plugin.
//!
//! Failures read `code: words`, with the same codes as the plugin's.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

use sha2::{Digest, Sha256};
use tokio::io::AsyncWriteExt;
use zeron_proto::{
    ChatGitAction, ChatGitCommit, ChatGitFile, ChatGitRead, ChatGitStage, ChatGitStatus,
    GitHistoryPage,
};

use crate::repos::{GIT_HISTORY_MAX_LIMIT, hex, parse_history_log, parse_history_refs};

const READ_TIMEOUT: Duration = Duration::from_secs(25);
const WRITE_TIMEOUT: Duration = Duration::from_secs(120);
const COMMIT_TIMEOUT: Duration = Duration::from_secs(180);
const NETWORK_TIMEOUT: Duration = Duration::from_secs(240);
const MAX_FILES: usize = 5_000;
const LOG_FORMAT: &str = "--format=%H%x00%P%x00%s%x00%an%x00%ae%x00%aI%x00";

type Result<T> = std::result::Result<T, String>;

struct Ran {
    ok: bool,
    stdout: String,
    stderr: String,
}

impl Ran {
    fn said(&self) -> &str {
        let words = if self.stderr.trim().is_empty() {
            &self.stdout
        } else {
            &self.stderr
        };
        words.trim()
    }
}

async fn run(root: &Path, args: &[&str], stdin: Option<&str>, timeout: Duration) -> Result<Ran> {
    let mut command = tokio::process::Command::new("git");
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.as_std_mut().creation_flags(0x08000000);
    }
    command
        .arg("-C")
        .arg(root)
        .args(["-c", "core.quotepath=off", "-c", "color.ui=false", "-c", "core.fsmonitor=false"])
        .args(args)
        .env("LC_ALL", "C")
        .env("GIT_TERMINAL_PROMPT", "0")
        .env("GIT_OPTIONAL_LOCKS", "0")
        .stdin(if stdin.is_some() { Stdio::piped() } else { Stdio::null() })
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true);
    let mut child = command
        .spawn()
        .map_err(|error| format!("git: git failed to start: {error}"))?;
    let _tree = crate::git_tree::GitTree::adopt(&child);
    let pipe = child.stdin.take();
    let work = async {
        if let (Some(mut pipe), Some(text)) = (pipe, stdin) {
            let _ = pipe.write_all(text.as_bytes()).await;
        }
        child.wait_with_output().await
    };
    let output = tokio::time::timeout(timeout, work)
        .await
        .map_err(|_| "timeout: git took too long".to_string())?
        .map_err(|error| format!("git: {error}"))?;
    Ok(Ran {
        ok: output.status.success(),
        stdout: String::from_utf8_lossy(&output.stdout).into_owned(),
        stderr: String::from_utf8_lossy(&output.stderr).into_owned(),
    })
}

fn first_line(words: &str) -> String {
    let line = words
        .lines()
        .map(str::trim)
        .find(|line| !line.is_empty() && !line.starts_with("hint:"))
        .unwrap_or(words.trim());
    ["fatal:", "error:", "warning:"]
        .iter()
        .fold(line, |line, prefix| line.strip_prefix(prefix).unwrap_or(line).trim_start())
        .to_string()
}

fn classified(words: &str) -> String {
    let code = if words.contains("not a git repository") {
        "not_a_repo"
    } else if words.contains("dubious ownership") {
        "unsafe_dir"
    } else if words.contains("index.lock") {
        "locked"
    } else {
        "git"
    };
    format!("{code}: {}", first_line(words))
}

async fn git(root: &Path, args: &[&str], timeout: Duration) -> Result<String> {
    let ran = run(root, args, None, timeout).await?;
    if ran.ok {
        Ok(ran.stdout)
    } else {
        Err(classified(ran.said()))
    }
}

async fn probe(root: &Path, args: &[&str]) -> Result<Option<String>> {
    let ran = run(root, args, None, READ_TIMEOUT).await?;
    let out = ran.stdout.trim();
    Ok((ran.ok && !out.is_empty()).then(|| out.to_string()))
}

/// One write at a time in a checkout.
fn turnstile(root: &Path) -> Arc<tokio::sync::Mutex<()>> {
    static HELD: LazyLock<Mutex<HashMap<PathBuf, Arc<tokio::sync::Mutex<()>>>>> =
        LazyLock::new(Mutex::default);
    let mut held = HELD.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    held.retain(|_, lock| Arc::strong_count(lock) > 1);
    held.entry(root.to_path_buf()).or_default().clone()
}

#[derive(Default)]
struct Porcelain {
    branch: Option<String>,
    head_sha: Option<String>,
    upstream: Option<String>,
    ahead: u32,
    behind: u32,
    files: Vec<Entry>,
}

struct Entry {
    x: char,
    y: char,
    file: ChatGitFile,
}

fn entry(x: char, y: char, path: &str, old_path: Option<&str>) -> Entry {
    let stage = match (x, y) {
        ('U', _) | ('?', _) | ('.', _) => ChatGitStage::None,
        (_, '.') => ChatGitStage::All,
        _ => ChatGitStage::Some,
    };
    let status = match if x == '.' { y } else { x } {
        'U' => "conflict",
        '?' | 'A' | 'C' => "added",
        'D' => "deleted",
        'R' => "renamed",
        _ => "modified",
    };
    Entry {
        x,
        y,
        file: ChatGitFile {
            path: path.to_string(),
            old_path: old_path.map(str::to_string),
            status: status.to_string(),
            stage,
        },
    }
}

fn parse_porcelain(out: &str) -> Porcelain {
    let mut status = Porcelain::default();
    let mut records = out.split('\0').filter(|record| !record.is_empty());
    while let Some(record) = records.next() {
        if let Some(header) = record.strip_prefix("# branch.") {
            match header.split_once(' ') {
                Some(("oid", sha)) if sha != "(initial)" => status.head_sha = Some(sha.to_string()),
                Some(("head", name)) if name != "(detached)" => status.branch = Some(name.to_string()),
                Some(("upstream", name)) => status.upstream = Some(name.to_string()),
                Some(("ab", counts)) => {
                    let mut counts = counts
                        .split(' ')
                        .map(|count| count.trim_start_matches(['+', '-']).parse().unwrap_or(0));
                    status.ahead = counts.next().unwrap_or(0);
                    status.behind = counts.next().unwrap_or(0);
                }
                _ => {}
            }
            continue;
        }
        let Some((kind, rest)) = record.split_once(' ') else {
            continue;
        };
        let letters = |rest: &str| {
            let mut letters = rest.chars();
            (letters.next().unwrap_or('.'), letters.next().unwrap_or('.'))
        };
        match kind {
            "?" => status.files.push(entry('?', '?', rest, None)),
            "1" => {
                if let Some(path) = rest.splitn(8, ' ').nth(7) {
                    let (x, y) = letters(rest);
                    status.files.push(entry(x, y, path, None));
                }
            }
            "2" => {
                let old = records.next();
                if let Some(path) = rest.splitn(9, ' ').nth(8) {
                    let (x, y) = letters(rest);
                    status.files.push(entry(x, y, path, old));
                }
            }
            "u" => {
                if let Some(path) = rest.splitn(10, ' ').nth(9) {
                    status.files.push(entry('U', 'U', path, None));
                }
            }
            _ => {}
        }
    }
    status
}

async fn porcelain(root: &Path) -> Result<(Porcelain, String)> {
    let out = git(
        root,
        &["status", "--porcelain=v2", "--branch", "-z", "--untracked-files=all"],
        READ_TIMEOUT,
    )
    .await?;
    Ok((parse_porcelain(&out), out))
}

async fn base_of(root: &Path) -> Result<Option<String>> {
    if let Some(base) = probe(
        root,
        &["symbolic-ref", "-q", "--short", "refs/remotes/origin/HEAD"],
    )
    .await?
    {
        return Ok(Some(base));
    }
    for base in ["origin/main", "origin/master", "main", "master"] {
        let commit = format!("{base}^{{commit}}");
        if probe(root, &["rev-parse", "-q", "--verify", &commit]).await?.is_some() {
            return Ok(Some(base.to_string()));
        }
    }
    Ok(None)
}

async fn unfinished(root: &Path) -> Result<Option<String>> {
    for (name, state) in [
        ("REBASE_HEAD", "rebase"),
        ("MERGE_HEAD", "merge"),
        ("CHERRY_PICK_HEAD", "cherryPick"),
        ("REVERT_HEAD", "revert"),
    ] {
        if probe(root, &["rev-parse", "-q", "--verify", name]).await?.is_some() {
            return Ok(Some(state.to_string()));
        }
    }
    Ok(None)
}

pub async fn status(root: &Path) -> Result<ChatGitStatus> {
    let (found, out) = porcelain(root).await?;
    let base = base_of(root).await?;
    let (mut base_ahead, mut base_behind) = (0, 0);
    if let (Some(base), Some(_)) = (&base, &found.head_sha) {
        let range = format!("{base}...HEAD");
        if let Some(counts) = probe(root, &["rev-list", "--left-right", "--count", &range]).await? {
            let mut counts = counts.split_whitespace().map(|count| count.parse().unwrap_or(0));
            base_behind = counts.next().unwrap_or(0);
            base_ahead = counts.next().unwrap_or(0);
        }
    }
    let remotes = probe(root, &["remote"]).await?;
    let unfinished = unfinished(root).await?;

    let mut hasher = Sha256::new();
    hasher.update(out.as_bytes());
    hasher.update(format!("{base:?}{base_ahead}/{base_behind}{unfinished:?}"));
    let mut files: Vec<ChatGitFile> = found.files.into_iter().map(|entry| entry.file).collect();
    files.truncate(MAX_FILES);
    // An edit to a file git already calls modified leaves the status as it was.
    for file in &files {
        if let Ok(metadata) = tokio::fs::symlink_metadata(root.join(&file.path)).await {
            hasher.update(metadata.len().to_le_bytes());
            if let Ok(modified) = metadata.modified() {
                hasher.update(format!("{modified:?}"));
            }
        }
    }
    Ok(ChatGitStatus {
        root: root.to_string_lossy().into_owned(),
        revision: hex(&hasher.finalize()),
        branch: found.branch,
        head_sha: found.head_sha,
        upstream: found.upstream,
        ahead: found.ahead,
        behind: found.behind,
        base,
        base_ahead,
        base_behind,
        remote: remotes.and_then(|names| names.lines().next().map(str::to_string)),
        unfinished,
        files,
    })
}

async fn history(
    root: &Path,
    query: &str,
    all_branches: bool,
    cursor: usize,
    limit: usize,
) -> Result<GitHistoryPage> {
    let head_sha = probe(root, &["rev-parse", "-q", "--verify", "HEAD^{commit}"]).await?;
    let mut page = GitHistoryPage {
        commits: Vec::new(),
        branch_tips: Vec::new(),
        head_sha,
        next_cursor: None,
        total_count: None,
        head_commit_count: None,
        comparison: None,
    };
    if page.head_sha.is_none() {
        // Without a commit `git log` fails, and so does any other reading of a folder that isn't a repository.
        git(root, &["rev-parse", "--git-dir"], READ_TIMEOUT).await?;
        return Ok(page);
    }
    let refs = git(
        root,
        &[
            "for-each-ref",
            "--format=%(refname)%00%(objectname)%00%(objecttype)%00%(*objectname)%00%(*objecttype)%00%(symref)%00",
            "refs/heads",
            "refs/remotes",
            "refs/tags",
        ],
        READ_TIMEOUT,
    )
    .await?;
    let limit = limit.clamp(1, GIT_HISTORY_MAX_LIMIT);
    let (skip, count) = (format!("--skip={cursor}"), format!("--max-count={}", limit + 1));
    let grep = format!("--grep={}", query.trim());
    let mut args = vec![
        "log", "--topo-order", "--no-color", "--no-decorate", "--no-show-signature", "--no-patch",
        LOG_FORMAT, &skip, &count,
    ];
    if !query.trim().is_empty() {
        args.extend(["--regexp-ignore-case", "--fixed-strings", &grep]);
    }
    args.push("HEAD");
    let (upstream, base);
    if all_branches {
        args.extend(["--branches", "--remotes", "--tags"]);
    } else {
        upstream = probe(
            root,
            &["rev-parse", "-q", "--abbrev-ref", "--symbolic-full-name", "@{upstream}"],
        )
        .await?;
        base = base_of(root).await?;
        args.extend(upstream.as_deref());
        args.extend(base.as_deref());
    }
    args.push("--");
    let log = git(root, &args, READ_TIMEOUT).await?;
    page.commits = parse_history_log(&log, &parse_history_refs(&refs));
    if page.commits.len() > limit {
        page.commits.truncate(limit);
        page.next_cursor = Some(cursor + limit);
    }
    Ok(page)
}

fn object_id(text: &str) -> Result<&str> {
    if (4..=64).contains(&text.len()) && text.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        Ok(text)
    } else {
        Err("bad_ref: That isn't a commit's id".into())
    }
}

async fn commit_of(root: &Path, sha: &str) -> Result<ChatGitCommit> {
    let out = git(
        root,
        &[
            "show",
            "-s",
            "--no-color",
            "--no-show-signature",
            "--format=%H%x00%P%x00%s%x00%b%x00%an%x00%ae%x00%aI%x00%cn",
            "--end-of-options",
            object_id(sha)?,
        ],
        READ_TIMEOUT,
    )
    .await?;
    let fields: Vec<&str> = out.split('\0').map(str::trim).collect();
    let [sha, parents, subject, body, author, email, at, committer] = fields[..] else {
        return Err("git: That commit couldn't be read".into());
    };
    Ok(ChatGitCommit {
        sha: sha.into(),
        parent_shas: parents.split_whitespace().map(str::to_string).collect(),
        subject: subject.into(),
        body: body.into(),
        author_name: author.into(),
        author_email: email.into(),
        authored_at: at.into(),
        committer_name: committer.into(),
    })
}

pub async fn read(root: &Path, read: ChatGitRead) -> Result<serde_json::Value> {
    let value = match read {
        ChatGitRead::Status => serde_json::to_value(status(root).await?),
        ChatGitRead::History { query, all_branches, cursor, limit } => {
            serde_json::to_value(history(root, &query, all_branches, cursor, limit).await?)
        }
        ChatGitRead::Commit { sha } => serde_json::to_value(commit_of(root, &sha).await?),
    };
    value.map_err(|error| format!("git: {error}"))
}

/// Paths go in through stdin, so neither their number nor a name git would read as a pattern matters.
async fn with_paths(root: &Path, args: &[&str], paths: &[String]) -> Result<()> {
    if paths.is_empty() || paths.iter().any(|path| path.is_empty() || path.contains('\0')) {
        return Err("bad_path: Say which files".into());
    }
    let mut all = vec!["--literal-pathspecs"];
    all.extend(args);
    all.extend(["--pathspec-from-file=-", "--pathspec-file-nul"]);
    let ran = run(root, &all, Some(&paths.join("\0")), WRITE_TIMEOUT).await?;
    if ran.ok { Ok(()) } else { Err(classified(ran.said())) }
}

async fn clean(root: &Path, paths: &[String]) -> Result<()> {
    for path in paths {
        let full = root.join(path);
        let parts = Path::new(path).components();
        if !parts.clone().all(|part| matches!(part, std::path::Component::Normal(_))) {
            return Err("bad_path: That file isn't in this checkout".into());
        }
        // A folder here is a repository of its own, which git wouldn't clean either.
        match tokio::fs::symlink_metadata(&full).await {
            Ok(metadata) if metadata.is_dir() => {
                return Err(format!("git: {path} is a repository of its own"));
            }
            Ok(_) => tokio::fs::remove_file(&full)
                .await
                .map_err(|error| format!("git: {path}: {error}"))?,
            Err(_) => continue,
        }
        let mut parent = full.parent();
        while let Some(folder) = parent.filter(|folder| *folder != root) {
            if tokio::fs::remove_dir(folder).await.is_err() {
                break;
            }
            parent = folder.parent();
        }
    }
    Ok(())
}

async fn discard(root: &Path, paths: &[String]) -> Result<()> {
    if paths.is_empty() {
        return Err("bad_path: Say which files".into());
    }
    let (found, _) = porcelain(root).await?;
    let wanted: std::collections::HashSet<&String> = paths.iter().collect();
    let (mut restore, mut remove, mut untracked) = (Vec::new(), Vec::new(), Vec::new());
    for Entry { x, y, file } in found.files {
        if !wanted.contains(&file.path) {
            continue;
        }
        match (x, y) {
            ('?', _) => untracked.push(file.path),
            ('R', _) => {
                restore.extend(file.old_path);
                remove.push(file.path);
            }
            // `.A` is a file added with `git add --intent-to-add`.
            ('A' | 'C', _) | ('.', 'A') => remove.push(file.path),
            _ if found.head_sha.is_none() => remove.push(file.path),
            _ => restore.push(file.path),
        }
    }
    if !restore.is_empty() {
        with_paths(root, &["restore", "--source=HEAD", "--staged", "--worktree"], &restore).await?;
    }
    if !remove.is_empty() {
        with_paths(root, &["rm", "-f", "-q", "-r"], &remove).await?;
    }
    clean(root, &untracked).await
}

async fn commit(root: &Path, message: &str, amend: bool) -> Result<()> {
    if message.trim().is_empty() {
        return Err("no_message: A commit needs a message".into());
    }
    let mut args = vec!["commit", "-q", "--cleanup=strip", "-F", "-"];
    if amend {
        args.push("--amend");
    }
    let ran = run(root, &args, Some(message), COMMIT_TIMEOUT).await?;
    if ran.ok {
        return Ok(());
    }
    let words = ran.said();
    Err(
        if ["nothing to commit", "nothing added to commit", "no changes added"]
            .iter()
            .any(|phrase| words.contains(phrase))
        {
            "nothing_staged: Nothing is staged to commit".into()
        } else if words.contains("Please tell me who you are") || words.contains("user.email") {
            "no_identity: git doesn't know who you are".into()
        } else {
            classified(words)
        },
    )
}

fn network_problem(ran: &Ran) -> Option<String> {
    let words = ran.said();
    let code = if ["Authentication failed", "Permission denied", "could not read Username"]
        .iter()
        .any(|phrase| words.contains(phrase))
    {
        "auth"
    } else if ["Could not resolve host", "unable to access"]
        .iter()
        .any(|phrase| words.contains(phrase))
    {
        "network"
    } else {
        return None;
    };
    Some(format!("{code}: {}", first_line(words)))
}

async fn push(root: &Path) -> Result<()> {
    if probe(root, &["symbolic-ref", "-q", "--short", "HEAD"]).await?.is_none() {
        return Err("detached: There's no branch to push".into());
    }
    let upstream = probe(
        root,
        &["rev-parse", "-q", "--abbrev-ref", "--symbolic-full-name", "@{upstream}"],
    )
    .await?;
    let remotes = probe(root, &["remote"]).await?;
    let remote = remotes.as_deref().and_then(|names| names.lines().next());
    let args = match (upstream, remote) {
        (Some(_), _) => vec!["push", "--porcelain"],
        (None, Some(remote)) => vec!["push", "--porcelain", "-u", remote, "HEAD"],
        (None, None) => return Err("no_remote: This repository has nowhere to push to".into()),
    };
    let ran = run(root, &args, None, NETWORK_TIMEOUT).await?;
    if ran.ok {
        return Ok(());
    }
    let all = format!("{}\n{}", ran.stdout, ran.stderr);
    if ["[rejected]", "non-fast-forward", "fetch first", "Updates were rejected"]
        .iter()
        .any(|phrase| all.contains(phrase))
    {
        return Err(format!("rejected: {}", first_line(ran.said())));
    }
    Err(network_problem(&ran).unwrap_or_else(|| classified(ran.said())))
}

async fn pull(root: &Path) -> Result<()> {
    if let Some(state) = unfinished(root).await? {
        return Err(format!("unfinished: Finish the {state} first"));
    }
    let ran = run(
        root,
        &["pull", "--rebase", "--autostash", "--no-edit"],
        None,
        NETWORK_TIMEOUT,
    )
    .await?;
    if ran.ok {
        return Ok(());
    }
    let words = ran.said().to_string();
    if unfinished(root).await?.as_deref() == Some("rebase") || words.contains("CONFLICT") {
        run(root, &["rebase", "--abort"], None, WRITE_TIMEOUT).await?;
        return Err(format!("pull_conflicts: {}", first_line(&words)));
    }
    if words.contains("no tracking information") {
        return Err("no_upstream: This branch isn't on a remote yet".into());
    }
    Err(network_problem(&ran).unwrap_or_else(|| classified(&words)))
}

async fn create_branch(root: &Path, name: &str, start: &str) -> Result<()> {
    let name = name.trim();
    let fits = !name.is_empty()
        && !name.starts_with('-')
        && run(root, &["check-ref-format", "--branch", name], None, READ_TIMEOUT).await?.ok;
    if !fits {
        return Err("bad_name: That can't be a branch's name".into());
    }
    let ran = run(root, &["switch", "-c", name, object_id(start)?], None, WRITE_TIMEOUT).await?;
    if ran.ok {
        return Ok(());
    }
    let words = ran.said();
    Err(if words.contains("would be overwritten") {
        format!("dirty: {}", first_line(words))
    } else if words.contains("already exists") {
        "exists: There's a branch by that name already".into()
    } else {
        classified(words)
    })
}

pub async fn act(root: &Path, action: ChatGitAction) -> Result<()> {
    let turnstile = turnstile(root);
    let _turn = turnstile.lock().await;
    match action {
        ChatGitAction::Stage { all: true, .. } => {
            git(root, &["add", "-A", "--", ":/"], WRITE_TIMEOUT).await.map(drop)
        }
        ChatGitAction::Stage { paths, .. } => with_paths(root, &["add", "-A"], &paths).await,
        ChatGitAction::Unstage { paths, all } => {
            let born = probe(root, &["rev-parse", "-q", "--verify", "HEAD"]).await?.is_some();
            match (born, all) {
                (true, true) => git(root, &["reset", "-q"], WRITE_TIMEOUT).await.map(drop),
                (true, false) => with_paths(root, &["reset", "-q"], &paths).await,
                (false, true) => {
                    git(root, &["rm", "-r", "-q", "--cached", "--", ":/"], WRITE_TIMEOUT).await.map(drop)
                }
                (false, false) => with_paths(root, &["rm", "-r", "-q", "--cached"], &paths).await,
            }
        }
        ChatGitAction::Discard { paths } => discard(root, &paths).await,
        ChatGitAction::Commit { message, amend } => commit(root, &message, amend).await,
        ChatGitAction::Push => push(root).await,
        ChatGitAction::Pull => pull(root).await,
        ChatGitAction::Fetch => {
            let ran = run(root, &["fetch", "--prune", "--quiet"], None, NETWORK_TIMEOUT).await?;
            if ran.ok {
                Ok(())
            } else {
                Err(network_problem(&ran).unwrap_or_else(|| classified(ran.said())))
            }
        }
        ChatGitAction::CreateBranch { name, start } => create_branch(root, &name, &start).await,
    }
}
