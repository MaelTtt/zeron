use std::collections::HashMap;
use std::sync::Arc;

use zeron_client as zc;
use zeron_proto as zp;

use super::CoreClient;
use crate::layout::display::ColorRole;
use crate::layout::syntax_color;

const MAX_LINES: usize = 6_000;
const MAX_LINE_CHARS: usize = 1_000;
const MAX_HIGHLIGHT_BYTES: usize = 256 * 1024;

/// `code` is one the host gives (`rejected`, `auth`, `locked`…) or one of the phone's own:
/// `offline`, `old_engine`, `other`.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum GitError {
    #[error("{code}: {words}")]
    Refused { code: String, words: String },
}

impl From<zc::ClientError> for GitError {
    fn from(error: zc::ClientError) -> Self {
        use zc::ClientError as E;
        let refused = |code: &str, words: String| GitError::Refused { code: code.to_owned(), words };
        match error {
            E::HostError(words) if words == "no turn recorded" => refused("no_turn", words),
            E::HostError(words) => match words.split_once(": ") {
                Some((code, rest))
                    if !code.is_empty() && code.bytes().all(|b| b.is_ascii_lowercase() || b == b'_') =>
                {
                    refused(code, rest.to_owned())
                }
                _ => refused("other", words),
            },
            E::HostUnavailable(words) if words.ends_with("timed out") => refused("timeout", words),
            E::HostUnavailable(words) | E::Network(words) => refused("offline", words),
            E::Unsupported(words) => refused("old_engine", words),
            other => refused("other", other.to_string()),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GitFileKind {
    Added,
    Modified,
    Deleted,
    Renamed,
    Conflict,
}

impl GitFileKind {
    fn named(status: &str) -> Self {
        match status {
            "added" | "untracked" | "copied" => Self::Added,
            "deleted" => Self::Deleted,
            "renamed" => Self::Renamed,
            "conflict" | "unmerged" => Self::Conflict,
            _ => Self::Modified,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GitStage {
    Unstaged,
    Partial,
    Staged,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitStatusFile {
    pub path: String,
    pub old_path: Option<String>,
    pub kind: GitFileKind,
    pub stage: GitStage,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitStatus {
    pub root: String,
    /// Changes whenever a file, the index or a branch does.
    pub revision: String,
    pub branch: Option<String>,
    pub head_sha: Option<String>,
    pub upstream: Option<String>,
    pub ahead: u32,
    pub behind: u32,
    pub base: Option<String>,
    pub base_ahead: u32,
    pub base_behind: u32,
    pub remote: Option<String>,
    /// `merge`, `rebase`, `cherryPick` or `revert` while one is unfinished.
    pub unfinished: Option<String>,
    pub files: Vec<GitStatusFile>,
}

impl From<zp::ChatGitStatus> for GitStatus {
    fn from(s: zp::ChatGitStatus) -> Self {
        Self {
            root: s.root,
            revision: s.revision,
            branch: s.branch,
            head_sha: s.head_sha,
            upstream: s.upstream,
            ahead: s.ahead,
            behind: s.behind,
            base: s.base,
            base_ahead: s.base_ahead,
            base_behind: s.base_behind,
            remote: s.remote,
            unfinished: s.unfinished,
            files: s
                .files
                .into_iter()
                .map(|f| GitStatusFile {
                    kind: GitFileKind::named(&f.status),
                    path: f.path,
                    old_path: f.old_path,
                    stage: match f.stage {
                        zp::ChatGitStage::None => GitStage::Unstaged,
                        zp::ChatGitStage::Some => GitStage::Partial,
                        zp::ChatGitStage::All => GitStage::Staged,
                    },
                })
                .collect(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum GitScope {
    Working,
    Branch { base: String },
    Turn,
    Commit { sha: String },
}

impl From<GitScope> for zc::DiffScope {
    fn from(scope: GitScope) -> Self {
        match scope {
            GitScope::Working => Self::Working,
            GitScope::Branch { base } => Self::Branch { base },
            GitScope::Turn => Self::Turn,
            GitScope::Commit { sha } => Self::Commit { sha },
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum GitAction {
    Stage { paths: Vec<String> },
    StageAll,
    Unstage { paths: Vec<String> },
    UnstageAll,
    Discard { paths: Vec<String> },
    Commit { message: String, amend: bool },
    Push,
    Pull,
    Fetch,
    CreateBranch { name: String, start: String },
}

impl From<GitAction> for zp::ChatGitAction {
    fn from(action: GitAction) -> Self {
        match action {
            GitAction::Stage { paths } => Self::Stage { paths, all: false },
            GitAction::StageAll => Self::Stage { paths: Vec::new(), all: true },
            GitAction::Unstage { paths } => Self::Unstage { paths, all: false },
            GitAction::UnstageAll => Self::Unstage { paths: Vec::new(), all: true },
            GitAction::Discard { paths } => Self::Discard { paths },
            GitAction::Commit { message, amend } => Self::Commit { message, amend },
            GitAction::Push => Self::Push,
            GitAction::Pull => Self::Pull,
            GitAction::Fetch => Self::Fetch,
            GitAction::CreateBranch { name, start } => Self::CreateBranch { name, start },
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitDiffFile {
    pub path: String,
    pub old_path: Option<String>,
    pub kind: GitFileKind,
    pub additions: u32,
    pub deletions: u32,
    pub binary: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DiffLineKind {
    Hunk,
    Context,
    Added,
    Removed,
}

/// Offsets count UTF-16 units, as the platform's text does.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DiffSpan {
    pub start: u32,
    pub end: u32,
    pub color: ColorRole,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DiffLine {
    pub kind: DiffLineKind,
    pub old_line: Option<u32>,
    pub new_line: Option<u32>,
    pub text: String,
    pub spans: Vec<DiffSpan>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DiffBody {
    pub lines: Vec<DiffLine>,
    /// Lines are missing: the file's diff is longer than what is shown.
    pub cut: bool,
}

#[derive(Debug, uniffi::Object)]
pub struct GitDiff {
    files: Vec<GitDiffFile>,
    patch: String,
    sections: HashMap<String, std::ops::Range<usize>>,
    truncated: bool,
    checksum: String,
}

#[uniffi::export]
impl GitDiff {
    pub fn files(&self) -> Vec<GitDiffFile> {
        self.files.clone()
    }

    /// Some files or lines are missing: everything together is too long to send.
    pub fn truncated(&self) -> bool {
        self.truncated
    }

    pub fn checksum(&self) -> String {
        self.checksum.clone()
    }

    pub fn body(&self, path: String) -> DiffBody {
        match self.sections.get(&path) {
            Some(range) => read_section(&self.patch[range.clone()], &path),
            None => DiffBody { lines: Vec::new(), cut: self.truncated },
        }
    }
}

impl GitDiff {
    fn new(diff: zp::CheckoutDiff) -> Self {
        let sections = sections(&diff.patch);
        Self {
            files: diff
                .files
                .into_iter()
                .map(|f| GitDiffFile {
                    kind: GitFileKind::named(&f.status),
                    path: f.path,
                    old_path: f.old_path,
                    additions: f.additions,
                    deletions: f.deletions,
                    binary: f.binary,
                })
                .collect(),
            patch: diff.patch,
            sections,
            truncated: diff.truncated,
            checksum: diff.checksum,
        }
    }
}

fn sections(patch: &str) -> HashMap<String, std::ops::Range<usize>> {
    const HEAD: &str = "diff --git ";
    let mut starts: Vec<usize> = patch.match_indices("\ndiff --git ").map(|(at, _)| at + 1).collect();
    if patch.starts_with(HEAD) {
        starts.insert(0, 0);
    }
    let ends = starts.iter().skip(1).copied().chain([patch.len()]);
    starts
        .iter()
        .zip(ends)
        .filter_map(|(&start, end)| Some((section_path(&patch[start..end])?, start..end)))
        .collect()
}

fn section_path(section: &str) -> Option<String> {
    let header: Vec<&str> = section.split('\n').take_while(|line| !line.starts_with("@@ ")).collect();
    let after = |mark: &str| header.iter().find_map(|line| line.strip_prefix(mark)).map(unquoted);
    if let Some(path) = after("rename to ").or_else(|| after("copy to ")) {
        return Some(path);
    }
    let named = |mark: &str, side: &str| {
        after(mark).filter(|path| path != "/dev/null").and_then(|path| path.strip_prefix(side).map(str::to_owned))
    };
    if let Some(path) = named("+++ ", "b/").or_else(|| named("--- ", "a/")) {
        return Some(path);
    }
    // Only the mode or a binary changed, so the one line to go by is `diff --git a/path b/path`.
    let both = header.first()?.strip_prefix("diff --git ")?;
    if both.starts_with('"') {
        return unquoted(both.split("\" \"").nth(1).map_or(both, |b| b.trim_end_matches('"')))
            .strip_prefix("b/")
            .map(str::to_owned);
    }
    let half = both.len().checked_sub(1)? / 2;
    both.get(half + 1..)?.strip_prefix("b/").map(str::to_owned)
}

/// Git writes a path with unusual characters as a C string, and ends one with spaces with a tab.
fn unquoted(path: &str) -> String {
    let path = path.trim_end_matches(['\t', '\r']);
    let quoted = path.strip_prefix('"').and_then(|p| p.strip_suffix('"'));
    let Some(path) = quoted.or_else(|| path.contains('\\').then_some(path)) else {
        return path.to_owned();
    };
    let mut out = Vec::with_capacity(path.len());
    let mut bytes = path.bytes().peekable();
    while let Some(byte) = bytes.next() {
        if byte != b'\\' {
            out.push(byte);
            continue;
        }
        match bytes.next() {
            Some(digit @ b'0'..=b'7') => {
                let mut value = u32::from(digit - b'0');
                for _ in 0..2 {
                    match bytes.peek() {
                        Some(next @ b'0'..=b'7') => value = value * 8 + u32::from(next - b'0'),
                        _ => break,
                    }
                    bytes.next();
                }
                out.push(value.to_le_bytes()[0]);
            }
            Some(b'n') => out.push(b'\n'),
            Some(b't') => out.push(b'\t'),
            Some(b'r') => out.push(b'\r'),
            Some(other) => out.push(other),
            None => {}
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// `@@ -12,3 +14,5 @@ fn name` as the two starts, the two lengths, and what follows.
fn hunk_head(line: &str) -> Option<([u32; 4], &str)> {
    let (ranges, context) = line.strip_prefix("@@ -")?.split_once(" @@")?;
    let (old, new) = ranges.split_once(" +")?;
    let range = |text: &str| -> Option<(u32, u32)> {
        match text.split_once(',') {
            Some((start, len)) => Some((start.parse().ok()?, len.parse().ok()?)),
            None => Some((text.parse().ok()?, 1)),
        }
    };
    let ((old_at, old_len), (new_at, new_len)) = (range(old)?, range(new)?);
    Some(([old_at, old_len, new_at, new_len], context.trim()))
}

fn shown(text: &str) -> String {
    let text = text.strip_suffix('\r').unwrap_or(text).replace('\t', "    ");
    match text.char_indices().nth(MAX_LINE_CHARS) {
        Some((end, _)) => format!("{}…", &text[..end]),
        None => text,
    }
}

fn read_section(section: &str, path: &str) -> DiffBody {
    let mut lines: Vec<DiffLine> = Vec::new();
    let mut cut = false;
    let mut source = section.split('\n');
    let color = section.len() <= MAX_HIGHLIGHT_BYTES;
    while let Some(line) = source.next() {
        let Some(([mut old, mut old_left, mut new, mut new_left], context)) = hunk_head(line) else {
            continue;
        };
        if lines.len() >= MAX_LINES {
            cut = true;
            break;
        }
        lines.push(DiffLine {
            kind: DiffLineKind::Hunk,
            old_line: Some(old),
            new_line: Some(new),
            text: shown(context),
            spans: Vec::new(),
        });
        let from = lines.len();
        while old_left > 0 || new_left > 0 {
            let Some(line) = source.next() else {
                cut = true;
                break;
            };
            let (kind, text) = match line.as_bytes().first() {
                Some(b'+') => (DiffLineKind::Added, &line[1..]),
                Some(b'-') => (DiffLineKind::Removed, &line[1..]),
                Some(b' ') => (DiffLineKind::Context, &line[1..]),
                Some(b'\\') => continue,
                // Some tools strip the one space of an empty line.
                None => (DiffLineKind::Context, line),
                Some(_) => {
                    cut = true;
                    break;
                }
            };
            let (in_old, in_new) = (kind != DiffLineKind::Added, kind != DiffLineKind::Removed);
            if lines.len() < MAX_LINES {
                lines.push(DiffLine {
                    kind,
                    old_line: in_old.then_some(old),
                    new_line: in_new.then_some(new),
                    text: shown(text),
                    spans: Vec::new(),
                });
            } else {
                cut = true;
            }
            old += u32::from(in_old);
            new += u32::from(in_new);
            old_left = old_left.saturating_sub(u32::from(in_old));
            new_left = new_left.saturating_sub(u32::from(in_new));
        }
        if color {
            paint(&mut lines[from..], path, DiffLineKind::Added);
            paint(&mut lines[from..], path, DiffLineKind::Removed);
        }
    }
    DiffBody { lines, cut }
}

/// Colours one side of a hunk: its own lines, read together with the ones both sides share.
fn paint(lines: &mut [DiffLine], path: &str, side: DiffLineKind) {
    if !lines.iter().any(|line| line.kind == side) && side == DiffLineKind::Removed {
        return;
    }
    let picked: Vec<usize> = (0..lines.len())
        .filter(|&i| lines[i].kind == side || lines[i].kind == DiffLineKind::Context)
        .collect();
    let source = picked.iter().map(|&i| lines[i].text.as_str()).collect::<Vec<_>>().join("\n");
    let request = zeron_syntax::HighlightRequest { source: &source, path: Some(path), fence_tag: None };
    let Ok(document) = zeron_syntax::highlight(request) else {
        return;
    };
    for (&i, found) in picked.iter().zip(&document.lines) {
        let line = &mut lines[i];
        line.spans.clear();
        let (mut at, mut units) = (0usize, 0usize);
        for span in found {
            let (start, end) = (span.range.start, span.range.end);
            let (Some(before), Some(inside)) = (line.text.get(at..start), line.text.get(start..end)) else {
                continue;
            };
            let first = units + before.encode_utf16().count();
            let last = first + inside.encode_utf16().count();
            (at, units) = (end, last);
            let (Ok(start), Ok(end)) = (u32::try_from(first), u32::try_from(last)) else {
                continue;
            };
            line.spans.push(DiffSpan { start, end, color: syntax_color(span.kind) });
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GitRefKind {
    Branch,
    Remote,
    Tag,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitRef {
    pub kind: GitRefKind,
    pub label: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitHistoryItem {
    pub sha: String,
    pub parents: Vec<String>,
    pub subject: String,
    pub author_name: String,
    pub author_email: String,
    pub authored_at_ms: i64,
    pub refs: Vec<GitRef>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitHistory {
    pub commits: Vec<GitHistoryItem>,
    pub head_sha: Option<String>,
    pub next_cursor: Option<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GitCommitInfo {
    pub sha: String,
    pub parents: Vec<String>,
    pub subject: String,
    pub body: String,
    pub author_name: String,
    pub author_email: String,
    pub authored_at_ms: i64,
    pub committer_name: String,
}

fn epoch_ms(at: &str) -> i64 {
    chrono::DateTime::parse_from_rfc3339(at).map_or(0, |at| at.timestamp_millis())
}

/// One stroke of a row: from lane `from_lane` at height `top` to lane `to_lane` at `bottom`,
/// heights being halves of the row (0, 1 or 2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct GraphStroke {
    pub from_lane: u16,
    pub to_lane: u16,
    pub top: u8,
    pub bottom: u8,
    pub hue: u16,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GraphRow {
    pub lane: u16,
    pub hue: u16,
    pub width: u16,
    pub strokes: Vec<GraphStroke>,
}

#[uniffi::export]
pub fn git_graph(commits: Vec<GitHistoryItem>) -> Vec<GraphRow> {
    graph(commits.iter().map(|commit| (commit.sha.as_str(), commit.parents.as_slice())))
}

/// Each lane waits for the next commit of one line of history, and a commit takes the first
/// lane waiting for it. The same drawing as the desktop's `plugins-builtin/git/graph.luau`.
fn graph<'a>(commits: impl Iterator<Item = (&'a str, &'a [String])>) -> Vec<GraphRow> {
    let mut lanes: Vec<Option<(&'a str, u16)>> = Vec::new();
    let mut hues = 0u16;
    let mut fresh = || {
        hues = hues.wrapping_add(1);
        hues - 1
    };
    let free = |lanes: &mut Vec<Option<(&'a str, u16)>>, not: Option<usize>| {
        let slot = (0..lanes.len()).find(|&j| lanes[j].is_none() && Some(j) != not);
        slot.unwrap_or_else(|| {
            lanes.push(None);
            if Some(lanes.len() - 1) == not {
                lanes.push(None);
            }
            lanes.len() - 1
        })
    };
    let lane_id = |lane: usize| u16::try_from(lane).unwrap_or(u16::MAX);
    let mut rows = Vec::new();
    for (sha, parents) in commits {
        let waiting = lanes.iter().position(|lane| lane.is_some_and(|(next, _)| next == sha));
        let (here, hue) = match waiting {
            Some(lane) => (lane, lanes[lane].map_or(0, |(_, hue)| hue)),
            None => (free(&mut lanes, None), fresh()),
        };
        let stroke = |from: usize, to: usize, top: u8, bottom: u8, hue: u16| GraphStroke {
            from_lane: lane_id(from),
            to_lane: lane_id(to),
            top,
            bottom,
            hue,
        };
        let mut strokes = Vec::new();
        for (j, lane) in lanes.iter_mut().enumerate() {
            if let Some((_, hue)) = lane.take_if(|(next, _)| *next == sha) {
                strokes.push(stroke(j, here, 0, 1, hue));
            }
        }
        let passing: Vec<GraphStroke> = lanes
            .iter()
            .enumerate()
            .filter_map(|(j, lane)| lane.map(|(_, hue)| stroke(j, j, 0, 2, hue)))
            .collect();
        if let Some((first, others)) = parents.split_first() {
            lanes[here] = Some((first, hue));
            strokes.push(stroke(here, here, 1, 2, hue));
            for parent in others {
                let known = (0..lanes.len())
                    .find(|&j| j != here && lanes[j].is_some_and(|(next, _)| next == parent));
                let into = known.unwrap_or_else(|| {
                    let into = free(&mut lanes, Some(here));
                    lanes[into] = Some((parent, fresh()));
                    into
                });
                strokes.push(stroke(here, into, 1, 2, lanes[into].map_or(0, |(_, hue)| hue)));
            }
        }
        while lanes.last().is_some_and(Option::is_none) {
            lanes.pop();
        }
        let strokes: Vec<GraphStroke> = passing.into_iter().chain(strokes).collect();
        let widest = strokes.iter().map(|s| s.from_lane.max(s.to_lane)).max().unwrap_or(0);
        rows.push(GraphRow {
            lane: lane_id(here),
            hue,
            width: widest.max(lane_id(here)) + 1,
            strokes,
        });
    }
    rows
}

async fn on_runtime<T, F>(future: F) -> Result<T, GitError>
where
    F: std::future::Future<Output = Result<T, zc::ClientError>> + Send + 'static,
    T: Send + 'static,
{
    zc::runtime::run(future).await.map_err(Into::into)
}

#[uniffi::export]
impl CoreClient {
    pub async fn git_status(&self, chat_id: String) -> Result<GitStatus, GitError> {
        let client = self.client.clone();
        on_runtime(async move { client.git_status(&chat_id).await }).await.map(Into::into)
    }

    pub async fn git_diff(
        &self,
        chat_id: String,
        root: String,
        scope: GitScope,
    ) -> Result<Arc<GitDiff>, GitError> {
        let client = self.client.clone();
        on_runtime(async move {
            let diff = client.git_diff(&chat_id, &root, &scope.into()).await?;
            Ok(Arc::new(GitDiff::new(diff)))
        })
        .await
    }

    pub async fn git_history(
        &self,
        chat_id: String,
        query: String,
        all_branches: bool,
        cursor: u32,
        limit: u32,
    ) -> Result<GitHistory, GitError> {
        let client = self.client.clone();
        let page = on_runtime(async move {
            client.git_history(&chat_id, &query, all_branches, cursor as usize, limit as usize).await
        })
        .await?;
        let head = page.head_sha.clone();
        Ok(GitHistory {
            commits: page.commits.into_iter().map(Into::into).collect(),
            head_sha: head,
            next_cursor: page.next_cursor.and_then(|cursor| u32::try_from(cursor).ok()),
        })
    }

    pub async fn git_commit(&self, chat_id: String, sha: String) -> Result<GitCommitInfo, GitError> {
        let client = self.client.clone();
        let commit = on_runtime(async move { client.git_commit(&chat_id, &sha).await }).await?;
        Ok(GitCommitInfo {
            authored_at_ms: epoch_ms(&commit.authored_at),
            sha: commit.sha,
            parents: commit.parent_shas,
            subject: commit.subject,
            body: commit.body,
            author_name: commit.author_name,
            author_email: commit.author_email,
            committer_name: commit.committer_name,
        })
    }

    pub async fn run_git(&self, chat_id: String, action: GitAction) -> Result<(), GitError> {
        let client = self.client.clone();
        on_runtime(async move { client.run_git(&chat_id, action.into()).await }).await
    }
}

impl From<zp::GitHistoryCommit> for GitHistoryItem {
    fn from(commit: zp::GitHistoryCommit) -> Self {
        Self {
            authored_at_ms: epoch_ms(&commit.authored_at),
            sha: commit.sha,
            parents: commit.parent_shas,
            subject: commit.subject,
            author_name: commit.author_name,
            author_email: commit.author_email,
            refs: commit
                .refs
                .into_iter()
                .map(|r| GitRef {
                    kind: match r.kind {
                        zp::GitHistoryRefKind::Branch => GitRefKind::Branch,
                        zp::GitHistoryRefKind::Remote => GitRefKind::Remote,
                        zp::GitHistoryRefKind::Tag => GitRefKind::Tag,
                    },
                    label: r.label,
                })
                .collect(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn refused(error: zc::ClientError) -> String {
        let GitError::Refused { code, .. } = error.into();
        code
    }

    #[test]
    fn a_refusal_keeps_its_code() {
        use zc::ClientError as E;
        assert_eq!(refused(E::HostError("rejected: fetch first".into())), "rejected");
        assert_eq!(refused(E::HostError("no turn recorded".into())), "no_turn");
        assert_eq!(refused(E::HostError("Git said: no".into())), "other");
        assert_eq!(refused(E::HostUnavailable("RunChatGit on mac timed out".into())), "timeout");
        assert_eq!(refused(E::HostUnavailable("mac: connection closed".into())), "offline");
        assert_eq!(refused(E::Unsupported("ReadChatGit on mac".into())), "old_engine");
    }

    const PATCH: &str = "diff --git a/src/a.rs b/src/a.rs
index 1..2 100644
--- a/src/a.rs
+++ b/src/a.rs
@@ -1,3 +1,4 @@ fn main() {
 let one = 1;
-let two = \"old\";
+let two = \"é𝄞\"; // new
+\tlet three = 3;
 let four = 4;
@@ -20 +21 @@
--- a removed line that looks like a header
+++ and an added one
\\ No newline at end of file
diff --git a/old name.txt b/new name.txt
similarity index 100%
rename from old name.txt
rename to new name.txt
diff --git \"a/caf\\303\\251.txt\" \"b/caf\\303\\251.txt\"
deleted file mode 100644
--- \"a/caf\\303\\251.txt\"
+++ /dev/null
@@ -1 +0,0 @@
-bye
diff --git a/run.sh b/run.sh
old mode 100644
new mode 100755
";

    #[test]
    fn a_patch_is_cut_into_its_files() {
        let found = sections(PATCH);
        let mut paths: Vec<&str> = found.keys().map(String::as_str).collect();
        paths.sort_unstable();
        assert_eq!(paths, ["café.txt", "new name.txt", "run.sh", "src/a.rs"]);
        assert!(read_section(&PATCH[found["run.sh"].clone()], "run.sh").lines.is_empty());
        let gone = read_section(&PATCH[found["café.txt"].clone()], "café.txt");
        assert_eq!(gone.lines[1].kind, DiffLineKind::Removed);
        assert_eq!((gone.lines[1].old_line, gone.lines[1].new_line), (Some(1), None));
    }

    #[test]
    fn lines_carry_both_numbers_and_their_colours() {
        let body = read_section(&PATCH[sections(PATCH)["src/a.rs"].clone()], "src/a.rs");
        assert!(!body.cut);
        let numbers: Vec<_> = body.lines.iter().map(|l| (l.kind, l.old_line, l.new_line)).collect();
        use DiffLineKind::*;
        assert_eq!(numbers, [
            (Hunk, Some(1), Some(1)),
            (Context, Some(1), Some(1)),
            (Removed, Some(2), None),
            (Added, None, Some(2)),
            (Added, None, Some(3)),
            (Context, Some(3), Some(4)),
            (Hunk, Some(20), Some(21)),
            (Removed, Some(20), None),
            (Added, None, Some(21)),
        ]);
        assert_eq!(body.lines[0].text, "fn main() {");
        assert_eq!(body.lines[4].text, "    let three = 3;");
        assert_eq!(body.lines[7].text, "-- a removed line that looks like a header");

        let added = &body.lines[3];
        let units: Vec<u16> = added.text.encode_utf16().collect();
        let colored = |role: ColorRole| {
            let span = added.spans.iter().find(|s| s.color == role).unwrap();
            String::from_utf16(&units[span.start as usize..span.end as usize]).unwrap()
        };
        assert_eq!(colored(ColorRole::SyntaxKeyword), "let");
        assert!(colored(ColorRole::SyntaxString).contains("é𝄞"));
        assert_eq!(colored(ColorRole::SyntaxComment), "// new");
        assert!(body.lines[2].spans.iter().any(|s| s.color == ColorRole::SyntaxString));
    }

    #[test]
    fn a_patch_cut_short_says_so() {
        let body = read_section("diff --git a/a b/a\n@@ -1,9 +1,9 @@\n one\n# Zeron diff truncated\n", "a");
        assert!(body.cut);
        assert_eq!(body.lines.len(), 2);
    }

    fn drawn(commits: &[(&str, &[&str])]) -> Vec<GraphRow> {
        let owned: Vec<(&str, Vec<String>)> = commits
            .iter()
            .map(|(sha, parents)| (*sha, parents.iter().map(|p| (*p).to_owned()).collect()))
            .collect();
        graph(owned.iter().map(|(sha, parents)| (*sha, parents.as_slice())))
    }

    #[test]
    fn a_straight_history_stays_in_one_lane() {
        let rows = drawn(&[("c", &["b"]), ("b", &["a"]), ("a", &[])]);
        assert!(rows.iter().all(|row| row.lane == 0 && row.width == 1 && row.hue == 0));
        assert_eq!(rows[0].strokes.len(), 1);
        assert_eq!(rows[1].strokes.len(), 2);
        assert_eq!((rows[2].strokes[0].top, rows[2].strokes[0].bottom), (0, 1));
    }

    #[test]
    fn a_merge_opens_a_lane_that_closes_where_the_two_meet() {
        let rows = drawn(&[("m", &["a", "b"]), ("a", &["root"]), ("b", &["root"]), ("root", &[])]);
        let lanes: Vec<u16> = rows.iter().map(|row| row.lane).collect();
        assert_eq!(lanes, [0, 0, 1, 0]);
        assert!(rows[0].strokes.iter().any(|s| (s.from_lane, s.to_lane) == (0, 1)));
        assert!(rows[1].strokes.iter().any(|s| (s.from_lane, s.to_lane, s.top, s.bottom) == (1, 1, 0, 2)));
        let closing: Vec<u16> = rows[3].strokes.iter().map(|s| s.from_lane).collect();
        assert_eq!(closing, [0, 1]);
        assert_ne!(rows[1].hue, rows[2].hue);
    }

    #[test]
    fn a_root_met_before_other_lines_end_frees_its_lane() {
        let rows = drawn(&[("x", &[]), ("y", &["z"]), ("z", &[])]);
        assert_eq!(rows.iter().map(|row| row.lane).collect::<Vec<_>>(), [0, 0, 0]);
        assert_eq!(rows.iter().map(|row| row.hue).collect::<Vec<_>>(), [0, 1, 1]);
    }
}
