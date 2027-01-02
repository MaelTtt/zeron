//! The files as they were when each message was sent, so going back to a message can put them back.
//!
//! Only files change: the branch, its commits and what is staged stay as they are.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use super::turn_snapshot::{TreeSnapshot, snapshot_tree_onto};
use super::{CheckoutDiffSync, path_argument};
use crate::EngineError;
use crate::now_ms;
use crate::repos::Repos;

const DIR: &str = "rewind-snapshots";
const KEPT_POINTS: usize = 200;
const KEPT_FOR: Duration = Duration::from_secs(30 * 24 * 60 * 60);
const LISTED_FILES: usize = 200;
const GITLINK: &str = "160000";

static GATE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Point {
    message_id: String,
    root: PathBuf,
    tree: String,
    #[serde(default)]
    skipped: Vec<Vec<u8>>,
    at: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum FileChange {
    /// It was made since, so it goes.
    Remove,
    /// It was deleted since, so it comes back.
    Bring,
    Revert,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RewindFile {
    pub path: String,
    pub change: FileChange,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RewindFiles {
    pub root: PathBuf,
    pub files: Vec<RewindFile>,
    pub total: usize,
    /// The files as they are now; a restore refuses when they moved on from it.
    pub state: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RestoredFiles {
    pub restored: usize,
    pub left: Vec<String>,
}

struct Change {
    path: Vec<u8>,
    change: FileChange,
}

fn chat_dir(data_dir: &Path, chat_id: &str) -> PathBuf {
    let name: String = Sha256::digest(chat_id.as_bytes())[..16]
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect();
    data_dir.join(DIR).join(name)
}

fn points(dir: &Path) -> Vec<Point> {
    std::fs::read(dir.join("points.json"))
        .ok()
        .and_then(|raw| serde_json::from_slice(&raw).ok())
        .unwrap_or_default()
}

fn write_points(dir: &Path, points: &[Point]) -> std::io::Result<()> {
    let partial = dir.join("points.json.tmp");
    std::fs::write(&partial, serde_json::to_vec(points)?)?;
    std::fs::rename(partial, dir.join("points.json"))
}

pub(super) fn sweep(data_dir: &Path) {
    let parent = data_dir.join(DIR);
    tokio::task::spawn_blocking(move || {
        for entry in std::fs::read_dir(parent).into_iter().flatten().flatten() {
            let old = std::fs::metadata(entry.path().join("points.json"))
                .or_else(|_| entry.metadata())
                .and_then(|meta| meta.modified())
                .is_ok_and(|at| at.elapsed().is_ok_and(|age| age > KEPT_FOR));
            if old {
                let _ = std::fs::remove_dir_all(entry.path());
            }
        }
    });
}

pub(super) async fn keep(
    repos: &Repos,
    chat_id: &str,
    message_id: &str,
    root: &Path,
    tree: &TreeSnapshot,
) -> std::io::Result<()> {
    let _gate = GATE.lock().await;
    let dir = chat_dir(repos.data_dir(), chat_id);
    let mut known = points(&dir);
    // A message picked up again after a restart keeps the files it was first sent with.
    if known.iter().any(|point| point.message_id == message_id) {
        return Ok(());
    }
    tree.persist_into(dir.join("objects")).await?;
    known.push(Point {
        message_id: message_id.to_owned(),
        root: root.to_owned(),
        tree: tree.tree().to_owned(),
        skipped: tree.skipped().to_vec(),
        at: now_ms(),
    });
    let drop = known.len().saturating_sub(KEPT_POINTS);
    write_points(&dir, &known[drop..])
}

async fn changes_since(
    repos: &Repos,
    point: &Point,
    then: &TreeSnapshot,
) -> Result<(TreeSnapshot, Vec<Change>), EngineError> {
    let now = snapshot_tree_onto(repos, &point.root, Some(then)).await?;
    let raw = now
        .git(
            &point.root,
            "diff-index",
            &["diff", "--raw", "--no-renames", "-z", now.tree(), then.tree(), "--"],
            None,
        )
        .await?;
    Ok((now, parse_raw(&raw)))
}

fn parse_raw(raw: &[u8]) -> Vec<Change> {
    let mut fields = raw.split(|byte| *byte == 0).filter(|field| !field.is_empty());
    let mut changes = Vec::new();
    while let (Some(meta), Some(path)) = (fields.next(), fields.next()) {
        let meta = String::from_utf8_lossy(meta);
        let mut meta = meta.trim_start_matches(':').split(' ');
        let (old, new, status) = (meta.next(), meta.next(), meta.nth(2));
        // Another repository inside this one is never touched.
        if old == Some(GITLINK) || new == Some(GITLINK) {
            continue;
        }
        let change = match status.and_then(|status| status.chars().next()) {
            Some('A') => FileChange::Bring,
            Some('D') => FileChange::Remove,
            _ => FileChange::Revert,
        };
        changes.push(Change { path: path.to_vec(), change });
    }
    changes
}

fn joined(paths: &[&[u8]]) -> Vec<u8> {
    paths.iter().flat_map(|path| path.iter().copied().chain([0])).collect()
}

fn remove_file(root: &Path, path: &[u8]) {
    let relative = PathBuf::from(path_argument(path));
    let _ = std::fs::remove_file(root.join(&relative));
    for parent in relative.ancestors().skip(1) {
        if parent.as_os_str().is_empty() || std::fs::remove_dir(root.join(parent)).is_err() {
            break;
        }
    }
}

impl CheckoutDiffSync {
    async fn point(
        &self,
        chat_id: &str,
        message_id: &str,
    ) -> Result<Option<(Point, TreeSnapshot)>, EngineError> {
        let repos = &self.inner.repos;
        let dir = chat_dir(repos.data_dir(), chat_id);
        let Some(point) = points(&dir)
            .into_iter()
            .find(|point| point.message_id == message_id && point.root.is_dir())
        else {
            return Ok(None);
        };
        let then = TreeSnapshot::reopen(
            repos,
            &point.root,
            &dir.join("objects"),
            point.tree.clone(),
            point.skipped.clone(),
        )
        .await?;
        Ok(Some((point, then)))
    }

    /// What putting the files back as they were at this message would change, or `None` when
    /// they weren't kept (not a git folder, or sent before this was).
    pub async fn rewind_files(
        &self,
        chat_id: &str,
        message_id: &str,
    ) -> Result<Option<RewindFiles>, EngineError> {
        let Some((point, then)) = self.point(chat_id, message_id).await? else {
            return Ok(None);
        };
        let (now, changes) = changes_since(&self.inner.repos, &point, &then).await?;
        Ok(Some(RewindFiles {
            root: point.root,
            total: changes.len(),
            files: changes
                .iter()
                .take(LISTED_FILES)
                .map(|change| RewindFile {
                    path: String::from_utf8_lossy(&change.path).into_owned(),
                    change: change.change,
                })
                .collect(),
            state: now.tree().to_owned(),
        }))
    }

    pub async fn restore_files(
        &self,
        chat_id: &str,
        message_id: &str,
        state: &str,
    ) -> Result<RestoredFiles, EngineError> {
        let _discard = self.inner.discard_lock.lock().await;
        let repos = &self.inner.repos;
        let Some((point, then)) = self.point(chat_id, message_id).await? else {
            return Err(EngineError::Other("The files at this message weren't kept".into()));
        };
        let root = &point.root;
        let (now, changes) = changes_since(repos, &point, &then).await?;
        if now.tree() != state {
            return Err(EngineError::Other(
                "The files changed since you looked. Check the list again.".into(),
            ));
        }
        keep(repos, chat_id, &format!("before-rewind:{}", now_ms()), root, &now)
            .await
            .map_err(|e| EngineError::Other(format!("The files as they are now couldn't be kept: {e}")))?;

        let of = |wanted: fn(&Change) -> bool| -> Vec<&[u8]> {
            changes.iter().filter(|c| wanted(c)).map(|c| c.path.as_slice()).collect()
        };
        then.git(root, "restore-index", &["read-tree", then.tree()], None).await?;
        let checkout: &[&str] = &["checkout-index", "-f", "-z", "--stdin"];

        // The ignore rules of back then decide which newer files were never the chat's to remove.
        let rules = of(|c| c.change != FileChange::Remove && c.path.ends_with(b".gitignore"));
        then.git(root, "restore-index", checkout, Some(joined(&rules))).await?;
        let added = of(|c| c.change == FileChange::Remove);
        let ignored: HashSet<Vec<u8>> = if added.is_empty() {
            HashSet::new()
        } else {
            // It exits with 1 when nothing is ignored.
            then.git(root, "restore-index", &["check-ignore", "--no-index", "-z", "--stdin"], Some(joined(&added)))
                .await
                .unwrap_or_default()
                .split(|byte| *byte == 0)
                .map(<[u8]>::to_vec)
                .collect()
        };
        let removed: Vec<Vec<u8>> = added
            .iter()
            .filter(|path| !ignored.contains(**path))
            .map(|path| path.to_vec())
            .collect();
        let folder = root.clone();
        tokio::task::spawn_blocking(move || removed.iter().for_each(|path| remove_file(&folder, path)))
            .await
            .map_err(|e| EngineError::Other(format!("restore task failed: {e}")))?;

        // Writing a file over a folder would take along what the folder still holds.
        let back: Vec<&[u8]> = of(|c| c.change != FileChange::Remove)
            .into_iter()
            .filter(|path| {
                !std::fs::symlink_metadata(root.join(path_argument(path))).is_ok_and(|meta| meta.is_dir())
            })
            .collect();
        then.git(root, "restore-index", checkout, Some(joined(&back))).await?;

        let (_, left) = changes_since(repos, &point, &then).await?;
        self.sync_all();
        Ok(RestoredFiles {
            restored: changes.len().saturating_sub(left.len()),
            left: left.iter().map(|c| String::from_utf8_lossy(&c.path).into_owned()).collect(),
        })
    }
}
