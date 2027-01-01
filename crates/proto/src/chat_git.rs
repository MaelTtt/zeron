use serde::{Deserialize, Serialize};

/// What a device asks about the repository a chat works in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReadChatGitRequest {
    pub chat_id: String,
    #[serde(flatten)]
    pub read: ChatGitRead,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "read", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum ChatGitRead {
    Status,
    History {
        #[serde(default)]
        query: String,
        #[serde(default)]
        all_branches: bool,
        #[serde(default)]
        cursor: usize,
        limit: usize,
    },
    Commit {
        sha: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RunChatGitRequest {
    pub chat_id: String,
    #[serde(flatten)]
    pub action: ChatGitAction,
}

/// An empty `paths` is refused: the whole tree is asked for by name, with `all`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "action", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum ChatGitAction {
    Stage {
        #[serde(default)]
        paths: Vec<String>,
        #[serde(default)]
        all: bool,
    },
    Unstage {
        #[serde(default)]
        paths: Vec<String>,
        #[serde(default)]
        all: bool,
    },
    Discard {
        paths: Vec<String>,
    },
    Commit {
        message: String,
        #[serde(default)]
        amend: bool,
    },
    Push,
    Pull,
    Fetch,
    CreateBranch {
        name: String,
        start: String,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum ChatGitStage {
    None,
    Some,
    All,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatGitFile {
    pub path: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub old_path: Option<String>,
    /// `added`, `modified`, `deleted`, `renamed` or `conflict`.
    pub status: String,
    pub stage: ChatGitStage,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatGitStatus {
    pub root: String,
    /// Changes whenever a file, the index or a branch does.
    pub revision: String,
    #[serde(default)]
    pub branch: Option<String>,
    #[serde(default)]
    pub head_sha: Option<String>,
    #[serde(default)]
    pub upstream: Option<String>,
    pub ahead: u32,
    pub behind: u32,
    #[serde(default)]
    pub base: Option<String>,
    pub base_ahead: u32,
    pub base_behind: u32,
    #[serde(default)]
    pub remote: Option<String>,
    /// `merge`, `rebase`, `cherryPick` or `revert` while one is unfinished.
    #[serde(default)]
    pub unfinished: Option<String>,
    pub files: Vec<ChatGitFile>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatGitCommit {
    pub sha: String,
    pub parent_shas: Vec<String>,
    pub subject: String,
    pub body: String,
    pub author_name: String,
    pub author_email: String,
    pub authored_at: String,
    pub committer_name: String,
}
