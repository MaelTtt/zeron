//! Goes back to an earlier message of a chat: it and all that follows leave the transcript, and
//! the agent starts a fresh session that is given only what was kept.

use std::future::Future;

use zeron_doc::{MessagePart, MessageRole, SessionDoc, SessionMessageEntry};
use zeron_proto::HarnessId;

use super::{HarnessSessionRef, SessionsEngine, lock};
use crate::EngineError;

const DROPPED_SESSIONS: usize = 40;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RewindPoint {
    pub text: String,
    /// Messages that would go, this one included; a reply in several parts counts once.
    pub messages: usize,
}

pub(super) fn history_carried(doc: &SessionDoc) {
    if let Some(mut mark) = doc.rewind_mark().filter(|mark| mark.pending) {
        mark.pending = false;
        if let Err(err) = doc.set_rewind_mark(&mark) {
            tracing::warn!(error = %err, "rewind mark write failed");
        }
    }
}

fn failed(err: impl std::fmt::Display) -> EngineError {
    EngineError::Other(err.to_string())
}

fn text_of(entry: &SessionMessageEntry) -> String {
    let texts: Vec<&str> = entry
        .parts
        .iter()
        .filter_map(|part| match part {
            MessagePart::Text { text, .. } => Some(text.as_str()),
            _ => None,
        })
        .collect();
    texts.join("\n\n")
}

impl SessionsEngine {
    pub fn rewind_point(&self, chat_id: &str, message_id: &str) -> Result<RewindPoint, EngineError> {
        let entries = self.doc_handle(chat_id)?.doc().read_entries().map_err(failed)?;
        let at = entries
            .iter()
            .position(|entry| entry.id == message_id && entry.role == MessageRole::User)
            .ok_or_else(|| failed("That message is no longer in this chat"))?;
        Ok(RewindPoint {
            text: text_of(&entries[at]),
            messages: entries[at..]
                .iter()
                .filter(|entry| entry.role != MessageRole::System && entry.continuation_of.is_none())
                .count(),
        })
    }

    fn refuse_while_working(&self, chat_id: &str) -> Result<(), EngineError> {
        if self.turn_in_flight(chat_id) || self.revival_pending(chat_id) {
            return Err(failed("Stop this chat before going back"));
        }
        Ok(())
    }

    /// `files` runs once the agent is gone and before any message does, so a restore that
    /// fails leaves the chat as it was.
    pub async fn rewind<T>(
        &self,
        chat_id: &str,
        message_id: &str,
        files: impl Future<Output = Result<T, EngineError>>,
    ) -> Result<(RewindPoint, T), EngineError> {
        self.rewind_point(chat_id, message_id)?;
        self.refuse_while_working(chat_id)?;
        let handle = self.doc_handle(chat_id)?;
        let _drain = handle.hold_drains().await;
        self.terminate(chat_id).await?;
        self.refuse_while_working(chat_id)?;
        let point = self.rewind_point(chat_id, message_id)?;
        let files = files.await?;

        self.inner.drop_limit_wait(chat_id);
        lock(&self.inner.revivals).remove(chat_id);
        self.inner.journal.clear_shutdown_interrupt(chat_id);

        let doc = handle.doc();
        let known = self.inner.owned_session(chat_id);
        let mut mark = doc.rewind_mark().unwrap_or_default();
        let marks = doc.provider_sessions().into_values().map(|mark| mark.session_id);
        for session in known.iter().map(|known| known.session_id.clone()).chain(marks) {
            if !session.is_empty() && !mark.dropped_sessions.contains(&session) {
                mark.dropped_sessions.push(session);
            }
        }
        let over = mark.dropped_sessions.len().saturating_sub(DROPPED_SESSIONS);
        mark.dropped_sessions.drain(..over);
        mark.pending = true;
        // Written first: cut off midway, the next run still starts afresh.
        doc.set_rewind_mark(&mark).map_err(failed)?;
        self.forget_session(chat_id, known);
        doc.truncate_messages(message_id).map_err(failed)?;
        let kept = doc.read_entries().map_err(failed)?;
        let last = kept.iter().rev().find(|entry| entry.role == MessageRole::User);
        if last.is_none() {
            mark.pending = false;
            doc.set_rewind_mark(&mark).map_err(failed)?;
        }
        doc.clear_provider_sessions().map_err(failed)?;
        doc.clear_context_usage().map_err(failed)?;
        handle.publish_messages();
        if let Some(last) = last {
            self.inner.note_message(chat_id, &text_of(last));
        }
        Ok((point, files))
    }

    fn forget_session(&self, chat_id: &str, known: Option<HarnessSessionRef>) {
        let Some(known) = known else { return };
        let harness: Option<HarnessId> = known.harness;
        lock(&self.inner.harness_sessions).insert(
            chat_id.to_owned(),
            HarnessSessionRef { session_id: String::new(), ..known.clone() },
        );
        if let Some(ws) = self.inner.workspace() {
            ws.set_chat_harness_session(chat_id, "", &known.cwd, harness);
        }
    }
}
