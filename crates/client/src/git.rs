use serde_json::{Value, json};
use zeron_proto::{
    ChatGitAction, ChatGitCommit, ChatGitRead, ChatGitStatus, CheckoutDiff, GitHistoryPage,
    ReadChatGitRequest, RunChatGitRequest,
};
use zeron_rpc::methods;

use crate::Client;
use crate::client::Backend;
use crate::error::{ClientError, Result};

/// Which changes of a chat's checkout to show.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DiffScope {
    /// Since the last commit, staged or not.
    Working,
    /// Since the branch left `base`.
    Branch { base: String },
    /// What the chat's last turn changed.
    Turn,
    Commit { sha: String },
}

impl DiffScope {
    pub(crate) fn params(&self, chat_id: &str, root: &str) -> Value {
        let mut params = json!({ "cwd": root, "chatId": chat_id, "mode": "" });
        match self {
            DiffScope::Working => {}
            DiffScope::Branch { base } => {
                params["mode"] = "branch".into();
                params["baseRef"] = base.as_str().into();
            }
            DiffScope::Turn => params["mode"] = "turn".into(),
            DiffScope::Commit { sha } => {
                params["mode"] = "commit".into();
                params["commitSha"] = sha.as_str().into();
            }
        }
        params
    }
}

fn bare(method: &str, error: ClientError) -> ClientError {
    match error {
        ClientError::HostError(words) => {
            let prefix = format!("{method}: ");
            ClientError::HostError(words.strip_prefix(&prefix).unwrap_or(&words).to_owned())
        }
        other => other,
    }
}

fn parse<T: serde::de::DeserializeOwned>(value: Value) -> Result<T> {
    serde_json::from_value(value).map_err(|e| ClientError::HostError(e.to_string()))
}

impl Client {
    fn chat_device(&self, chat_id: &str) -> Result<String> {
        self.inner
            .workspace
            .chat(chat_id)
            .map(|chat| chat.device_id.clone())
            .ok_or_else(|| ClientError::NotFound(chat_id.to_owned()))
    }

    async fn read_git<T: serde::de::DeserializeOwned>(
        &self,
        chat_id: &str,
        read: ChatGitRead,
    ) -> Result<T> {
        let device = self.chat_device(chat_id)?;
        let value = match self.inner.backend() {
            Backend::Demo(demo) => demo.read_git(chat_id, read).await?,
            Backend::Live(live) => {
                let request = ReadChatGitRequest { chat_id: chat_id.to_owned(), read };
                let params =
                    serde_json::to_value(&request).map_err(|e| ClientError::Internal(e.to_string()))?;
                live.relay
                    .call(&device, methods::READ_CHAT_GIT, params)
                    .await
                    .map_err(|e| bare(methods::READ_CHAT_GIT, e))?
            }
        };
        parse(value)
    }

    pub async fn git_status(&self, chat_id: &str) -> Result<ChatGitStatus> {
        self.read_git(chat_id, ChatGitRead::Status).await
    }

    pub async fn git_history(
        &self,
        chat_id: &str,
        query: &str,
        all_branches: bool,
        cursor: usize,
        limit: usize,
    ) -> Result<GitHistoryPage> {
        let read = ChatGitRead::History { query: query.to_owned(), all_branches, cursor, limit };
        self.read_git(chat_id, read).await
    }

    pub async fn git_commit(&self, chat_id: &str, sha: &str) -> Result<ChatGitCommit> {
        self.read_git(chat_id, ChatGitRead::Commit { sha: sha.to_owned() }).await
    }

    /// `root` is the checkout's own folder, as [`Client::git_status`] gives it.
    pub async fn git_diff(
        &self,
        chat_id: &str,
        root: &str,
        scope: &DiffScope,
    ) -> Result<CheckoutDiff> {
        let device = self.chat_device(chat_id)?;
        let value = match self.inner.backend() {
            Backend::Demo(demo) => return demo.git_diff(chat_id, scope).await,
            Backend::Live(live) => live
                .relay
                .call(&device, methods::GET_CHECKOUT_DIFF, scope.params(chat_id, root))
                .await
                .map_err(|e| bare(methods::GET_CHECKOUT_DIFF, e))?,
        };
        parse(value)
    }

    pub async fn run_git(&self, chat_id: &str, action: ChatGitAction) -> Result<()> {
        let device = self.chat_device(chat_id)?;
        match self.inner.backend() {
            Backend::Demo(demo) => demo.run_git(chat_id, action).await,
            Backend::Live(live) => {
                // The action itself is never sent twice. This read may be, so it is what finds
                // out that a kept link died while the phone slept.
                self.git_status(chat_id).await?;
                let request = RunChatGitRequest { chat_id: chat_id.to_owned(), action };
                let params =
                    serde_json::to_value(&request).map_err(|e| ClientError::Internal(e.to_string()))?;
                live.relay
                    .call_once(&device, methods::RUN_CHAT_GIT, params)
                    .await
                    .map(|_| ())
                    .map_err(|e| bare(methods::RUN_CHAT_GIT, e))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_refusal_is_read_without_the_name_of_the_call() {
        let error = bare(
            methods::RUN_CHAT_GIT,
            ClientError::HostError("RunChatGit: rejected: the remote moved".into()),
        );
        assert!(matches!(error, ClientError::HostError(words) if words == "rejected: the remote moved"));
    }

    #[test]
    fn each_scope_asks_for_its_own_diff() {
        let params = |scope: DiffScope| scope.params("chat", "/repo");
        assert_eq!(params(DiffScope::Working), json!({ "cwd": "/repo", "chatId": "chat", "mode": "" }));
        assert_eq!(
            params(DiffScope::Branch { base: "origin/main".into() }),
            json!({ "cwd": "/repo", "chatId": "chat", "mode": "branch", "baseRef": "origin/main" })
        );
        assert_eq!(params(DiffScope::Turn)["mode"], "turn");
        assert_eq!(
            params(DiffScope::Commit { sha: "abc".into() }),
            json!({ "cwd": "/repo", "chatId": "chat", "mode": "commit", "commitSha": "abc" })
        );
    }
}
