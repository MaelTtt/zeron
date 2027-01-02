//! Going back to an earlier message of a chat, as its host describes and does it.

use serde::Deserialize;

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RewindPreview {
    /// Messages that would go, the chosen one included.
    pub messages: u32,
    /// `None` when no files were kept for this message.
    pub files: Option<RewindFiles>,
    /// Another chat at work in the same folder, which keeps its files from being put back.
    #[serde(default)]
    pub working_beside: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RewindFiles {
    pub files: Vec<RewindFile>,
    /// All the files that differ; `files` may list only the first of them.
    pub total: u32,
    pub state: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RewindFile {
    pub path: String,
    /// `remove`, `bring` or `revert`.
    pub change: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Rewound {
    /// The removed message as it was sent, attachments included.
    pub text: String,
    pub files: Option<RestoredFiles>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RestoredFiles {
    pub restored: u32,
    /// Files that couldn't be put back.
    pub left: Vec<String>,
}
