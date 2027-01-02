//! What a resting phone keeps instead of its connections: one request the
//! server answers only when a watched chat has something to say.

use std::collections::HashMap;
use std::sync::OnceLock;
use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::client::Client;
use crate::error::{ClientError, Result};

/// The server answers by itself before this, so only a dead connection reaches it.
const GIVE_UP: Duration = Duration::from_secs(27 * 60);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum WatchState {
    Asks,
    Failed,
    Busy,
    Rest,
    /// Archived or deleted.
    Gone,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ChatSeen {
    pub state: WatchState,
    pub turn: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct ChatStanding {
    pub state: WatchState,
    #[serde(default)]
    pub turn: Option<String>,
    /// Whether this is what the request was waiting for.
    #[serde(default)]
    pub news: bool,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub preview: Option<String>,
}

fn http() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .timeout(GIVE_UP)
            .tcp_keepalive(Duration::from_secs(4 * 60))
            .build()
            .expect("reqwest client")
    })
}

impl Client {
    /// Waits for news of these chats, each with what was last seen of it. A chat
    /// not seen yet is answered at once. `None`: this server can't do it.
    pub async fn watch_chats(
        &self,
        chats: HashMap<String, Option<ChatSeen>>,
    ) -> Result<Option<HashMap<String, ChatStanding>>> {
        #[derive(Deserialize)]
        struct Reply {
            chats: HashMap<String, ChatStanding>,
        }
        let Some((edge, bearer)) = self.edge_access().await? else {
            return Ok(None);
        };
        let response = http()
            .post(crate::live::urls::registry_watch(&edge, self.org_id(), self.device_id()))
            .bearer_auth(bearer)
            .json(&serde_json::json!({ "chats": chats }))
            .send()
            .await
            .map_err(|e| ClientError::Network(e.to_string()))?;
        let status = response.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Ok(None);
        }
        if !status.is_success() {
            return Err(ClientError::Network(format!("chat watch http {status}")));
        }
        let reply: Reply = response.json().await.map_err(|e| ClientError::Network(e.to_string()))?;
        Ok(Some(reply.chats))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn speaks_the_servers_words() {
        let seen = ChatSeen { state: WatchState::Rest, turn: Some("t1".into()) };
        assert_eq!(serde_json::to_string(&seen).unwrap(), r#"{"state":"rest","turn":"t1"}"#);
        let told: ChatStanding =
            serde_json::from_str(r#"{"state":"asks","turn":null,"news":true,"title":"Fix login","preview":null}"#).unwrap();
        assert!(told.news && told.state == WatchState::Asks && told.turn.is_none());
    }
}
