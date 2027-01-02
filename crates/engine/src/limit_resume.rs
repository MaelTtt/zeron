//! Carries on a turn that the plan's usage limit stopped, once that limit resets.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use chrono::{DateTime, Local, Utc};
use futures::future::BoxFuture;
use serde::{Deserialize, Serialize};
use zeron_doc::{MessagePart, MessageRole};
use zeron_proto::{
    AgentAccount, AgentEvent, DoneStatus, HarnessId, SessionStatus, WaitingKind, WaitingOn,
    run_errors::{ProviderProblem, provider_problem},
};

use super::{Inner, Revival, SessionsEngine, answered_in, continue_prompt, lock, native_command};
use crate::now_ms;

const TICK: Duration = Duration::from_secs(15);
/// The provider's clock and ours differ, and a limit can lift a little after the time it gave.
const AFTER_RESET_MS: i64 = 90_000;
const LEAST_WAIT_MS: i64 = 5 * 60_000;
/// A usage reading is kept for half a minute, so one taken just before the limit looks unspent.
const LOOKUPS: u32 = 3;
const LOOKUP_GAP: Duration = Duration::from_secs(40);
const SPENT: f32 = 0.985;
const MAX_TRIES: u32 = 4;
/// Past this, an engine that was off at the reset leaves the chat alone.
const TOO_LATE_MS: i64 = 24 * 60 * 60_000;

pub type LimitLookup =
    Arc<dyn Fn(HarnessId) -> BoxFuture<'static, Option<DateTime<Utc>>> + Send + Sync>;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct LimitWait {
    message_id: String,
    plan: HarnessId,
    since: i64,
    at: i64,
    tries: u32,
}

#[derive(Default)]
pub(super) struct LimitResume {
    lookup: Mutex<Option<LimitLookup>>,
    blocked: Mutex<std::collections::HashSet<String>>,
    waits: Mutex<HashMap<String, LimitWait>>,
    tries: Mutex<HashMap<String, (String, u32)>>,
}

impl LimitWait {
    pub(super) fn waiting(&self) -> zeron_proto::SessionWaiting {
        zeron_proto::SessionWaiting {
            since: DateTime::from_timestamp_millis(self.since).unwrap_or_else(Utc::now),
            on: vec![WaitingOn::runtime(
                "usage-limit",
                WaitingKind::UsageLimit,
                label(self.plan, self.at, now_ms()),
            )],
        }
    }
}

fn label(plan: HarnessId, at: i64, now: i64) -> String {
    let local = |ms| DateTime::from_timestamp_millis(ms).unwrap_or_else(Utc::now).with_timezone(&Local);
    let (at, now) = (local(at), local(now));
    let plan = match plan {
        HarnessId::ClaudeCode => "Claude",
        HarnessId::Codex => "Codex",
        HarnessId::Droid => "Droid",
        _ => "the plan",
    };
    let when = if at.date_naive() == now.date_naive() {
        at.format("%H:%M")
    } else {
        at.format("%a %H:%M")
    };
    format!("{plan}'s limit to reset at {when}")
}

/// Whose plan a run uses. Droid can run a model added by hand on another subscription.
fn plan_of(harness: HarnessId, model: Option<&str>) -> HarnessId {
    let model = model.unwrap_or_default().to_ascii_lowercase();
    if harness != HarnessId::Droid || !model.starts_with("custom:") {
        harness
    } else if model.contains("claude") {
        HarnessId::ClaudeCode
    } else if model.contains("gpt") || model.contains("codex") {
        HarnessId::Codex
    } else {
        harness
    }
}

/// When the login in use can run again, or `None` while no limit of its plan is spent.
pub(crate) fn resets_at(accounts: &[AgentAccount], harness: HarnessId) -> Option<DateTime<Utc>> {
    let spent: Vec<_> = accounts
        .iter()
        .filter(|account| account.harness == harness && account.active)
        .flat_map(|account| &account.usage_windows)
        .filter(|window| window.used_fraction >= SPENT)
        .filter_map(|window| Some((window.label.as_str(), window.resets_at?)))
        .collect();
    let whole_plan = |label: &str| matches!(label, "Session" | "Week" | "Month");
    let of_plan = spent.iter().any(|(label, _)| whole_plan(label));
    spent
        .iter()
        .filter(|(label, _)| !of_plan || whole_plan(label))
        .map(|(_, at)| *at)
        .max()
}

impl LimitResume {
    pub(super) fn wait_of(&self, chat_id: &str) -> Option<LimitWait> {
        lock(&self.waits).get(chat_id).cloned()
    }
}

impl Inner {
    pub(super) fn watch_for_limit(self: &Arc<Self>, chat_id: &str, event: &AgentEvent) {
        let limited = |message: &str| provider_problem(message) == Some(ProviderProblem::LimitReached);
        match event {
            AgentEvent::Error { message } if limited(message) => {
                lock(&self.limits.blocked).insert(chat_id.to_owned());
            }
            // The agent got past it by itself.
            AgentEvent::TextDelta { .. } | AgentEvent::ToolCall { .. } => {
                lock(&self.limits.blocked).remove(chat_id);
            }
            AgentEvent::Done { status, error, .. } => {
                let blocked = lock(&self.limits.blocked).remove(chat_id)
                    || error.as_deref().is_some_and(limited);
                if blocked && *status != DoneStatus::Interrupted {
                    let sessions = SessionsEngine { inner: self.clone() };
                    let chat_id = chat_id.to_owned();
                    let stops = self.user_stop_count(&chat_id);
                    tokio::spawn(async move { sessions.wait_for_limit(&chat_id, stops).await });
                }
            }
            _ => {}
        }
    }

    pub(super) fn drop_limit_wait(&self, chat_id: &str) -> bool {
        let dropped = lock(&self.limits.waits).remove(chat_id).is_some();
        if dropped {
            self.journal.clear_limit_wait(chat_id);
        }
        dropped
    }
}

impl SessionsEngine {
    /// Call once the chats can be opened: it also picks up the waits an earlier engine left.
    pub fn set_limit_lookup(&self, lookup: LimitLookup) {
        if lock(&self.inner.limits.lookup).replace(lookup).is_some() {
            return;
        }
        for (chat_id, raw) in self.inner.journal.limit_waits() {
            match serde_json::from_str::<LimitWait>(&raw) {
                Ok(wait) if now_ms() - wait.at < TOO_LATE_MS => {
                    lock(&self.inner.limits.waits).insert(chat_id.clone(), wait);
                    self.inner.set_status(&chat_id, SessionStatus::Idle, false);
                }
                _ => self.inner.journal.clear_limit_wait(&chat_id),
            }
        }
        let weak = Arc::downgrade(&self.inner);
        tokio::spawn(async move {
            loop {
                let Some(inner) = Weak::upgrade(&weak) else { return };
                SessionsEngine { inner }.resume_reset_limits();
                tokio::time::sleep(TICK).await;
            }
        });
    }

    async fn lookup_reset(&self, plan: HarnessId) -> Option<DateTime<Utc>> {
        let lookup = lock(&self.inner.limits.lookup).clone()?;
        lookup(plan).await
    }

    fn last_prompt(&self, chat_id: &str) -> Option<(String, String)> {
        let handle = self.doc_handle(chat_id).ok()?;
        let entries = handle.doc().read_entries().ok()?;
        let entry = entries.iter().rev().find(|e| e.role == MessageRole::User)?;
        entry.parts.iter().find_map(|part| match part {
            MessagePart::Text { text, .. } => Some((entry.id.clone(), text.clone())),
            _ => None,
        })
    }

    fn can_wait(&self, chat_id: &str) -> bool {
        self.inner
            .workspace()
            .and_then(|ws| ws.chat(chat_id).ok().flatten())
            .is_some_and(|chat| {
                !chat.archived && chat.child_kind != Some(zeron_proto::ChildKind::Subagent)
            })
    }

    async fn wait_for_limit(&self, chat_id: &str, stops: u64) {
        if lock(&self.inner.limits.lookup).is_none() || !self.can_wait(chat_id) {
            return;
        }
        let Some((message_id, text)) = self.last_prompt(chat_id) else {
            return;
        };
        let Some((request, harness)) = self.revival_request(chat_id, &text) else {
            return;
        };
        if native_command(&text, harness) {
            return;
        }
        let tries = match lock(&self.inner.limits.tries).get(chat_id) {
            Some((id, tries)) if *id == message_id => *tries,
            _ => 0,
        };
        if tries >= MAX_TRIES {
            tracing::info!(chat = %chat_id, tries, "usage limit: not waiting again for this message");
            return;
        }
        let plan = plan_of(harness, request.model.as_deref());
        let mut reset = None;
        for lookup in 0..LOOKUPS {
            if lookup > 0 {
                tokio::time::sleep(LOOKUP_GAP).await;
            }
            if self.turn_in_flight(chat_id) && lookup > 0 {
                return;
            }
            reset = self.lookup_reset(plan).await;
            if reset.is_some() {
                break;
            }
        }
        let Some(reset) = reset else {
            tracing::info!(chat = %chat_id, ?plan, "usage limit: no reset time known, so nothing to wait for");
            return;
        };
        let moved_on = self.turn_in_flight(chat_id)
            || self.inner.user_stop_count(chat_id) != stops
            || self.last_prompt(chat_id).is_none_or(|(id, _)| id != message_id);
        if moved_on || !self.can_wait(chat_id) {
            return;
        }
        let now = now_ms();
        let wait = LimitWait {
            message_id,
            plan,
            since: now,
            at: (reset.timestamp_millis() + AFTER_RESET_MS).max(now + LEAST_WAIT_MS),
            tries,
        };
        tracing::info!(chat = %chat_id, ?plan, at = wait.at, "usage limit: continuing once it resets");
        self.hold_for_limit(chat_id, wait);
    }

    fn hold_for_limit(&self, chat_id: &str, wait: LimitWait) {
        if let Ok(raw) = serde_json::to_string(&wait) {
            self.inner.journal.note_limit_wait(chat_id, &raw);
        }
        lock(&self.inner.limits.waits).insert(chat_id.to_owned(), wait);
        self.inner.set_status(chat_id, SessionStatus::Idle, false);
    }

    pub(super) fn stop_limit_wait(&self, chat_id: &str) -> bool {
        let dropped = self.inner.drop_limit_wait(chat_id);
        if dropped {
            self.inner.publish_waiting(chat_id);
        }
        dropped
    }

    fn resume_reset_limits(&self) {
        let waits: Vec<_> = lock(&self.inner.limits.waits)
            .iter()
            .map(|(chat, wait)| (chat.clone(), wait.clone()))
            .collect();
        for (chat_id, wait) in waits {
            self.inner.touch_session(&chat_id);
            let moved_on = || self.last_prompt(&chat_id).is_none_or(|(id, _)| id != wait.message_id);
            if !self.can_wait(&chat_id) || (wait.at <= now_ms() && moved_on()) {
                self.stop_limit_wait(&chat_id);
            } else if wait.at <= now_ms() && lock(&self.inner.revivals_starting).insert(chat_id.clone()) {
                let sessions = self.clone();
                tokio::spawn(async move {
                    sessions.resume_after_limit(&chat_id, wait).await;
                    lock(&sessions.inner.revivals_starting).remove(&chat_id);
                    if let Some(host) = sessions.inner.doc_host() {
                        host.kick_drains();
                    }
                });
            }
        }
    }

    async fn resume_after_limit(&self, chat_id: &str, wait: LimitWait) {
        self.ipc_port_ready(Duration::from_secs(10)).await;
        // Another window of the plan can still be spent.
        if let Some(reset) = self.lookup_reset(wait.plan).await {
            let at = reset.timestamp_millis() + AFTER_RESET_MS;
            if at > now_ms() {
                if self.inner.limits.wait_of(chat_id).as_ref() == Some(&wait) {
                    self.hold_for_limit(chat_id, LimitWait { at, ..wait });
                }
                return;
            }
        }
        if self.inner.limits.wait_of(chat_id).as_ref() != Some(&wait) {
            return;
        }
        let Some((message_id, text)) = self.last_prompt(chat_id) else {
            return;
        };
        let (Some((mut request, harness)), Some(host)) =
            (self.revival_request(chat_id, &text), self.inner.doc_host())
        else {
            self.stop_limit_wait(chat_id);
            return;
        };
        let entries = self
            .doc_handle(chat_id)
            .and_then(|handle| Ok(handle.doc().read_entries()?))
            .unwrap_or_default();
        let continuation = answered_in(&entries, &message_id).then(|| {
            continue_prompt(
                &text,
                "stopped when the plan's usage limit was reached, and that limit has reset since",
            )
        });
        lock(&self.inner.limits.tries)
            .insert(chat_id.to_owned(), (message_id.clone(), wait.tries + 1));
        lock(&self.inner.revivals).insert(
            chat_id.to_owned(),
            Revival { message_id: message_id.clone(), continuation },
        );
        request.resume = None;
        let parked = self.has_run(chat_id);
        if parked && let Err(err) = self.terminate(chat_id).await {
            tracing::warn!(chat = %chat_id, error = %err, "usage limit: ending the idle run failed");
        }
        match host
            .dispatch_with_source_context(self, chat_id, harness, request, Some(message_id.clone()))
            .await
        {
            Ok(run_id) => {
                tracing::info!(chat = %chat_id, %run_id, "usage limit reset: the chat continues");
            }
            Err(err) => {
                self.inner.drop_revival(chat_id, &message_id);
                tracing::warn!(chat = %chat_id, error = %err, "usage limit reset, but the chat couldn't continue");
                let note = format!(
                    "The usage limit has reset, but this chat couldn't continue by itself ({err}). \
                     Send a message to continue."
                );
                if let Ok(handle) = self.doc_handle(chat_id) {
                    let _ = handle.note_turn_failure(&message_id, &note);
                }
            }
        }
        self.stop_limit_wait(chat_id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use zeron_proto::AgentUsageWindow;

    fn account(harness: HarnessId, active: bool, windows: &[(&str, f32, i64)]) -> AgentAccount {
        let mut account: AgentAccount = serde_json::from_value(serde_json::json!({
            "id": "a", "harness": harness, "email": null, "planLabel": null, "active": active,
            "usageWindows": [], "usageFetchedAt": null, "usageError": null,
        }))
        .unwrap();
        account.usage_windows = windows
            .iter()
            .map(|(label, used, at)| AgentUsageWindow {
                label: (*label).into(),
                used_fraction: *used,
                resets_at: DateTime::from_timestamp(*at, 0),
            })
            .collect();
        account
    }

    #[test]
    fn the_last_spent_window_of_the_login_in_use_decides() {
        let at = |accounts: &[AgentAccount], harness| resets_at(accounts, harness).map(|at| at.timestamp());
        let claude = |windows: &[(&str, f32, i64)]| [account(HarnessId::ClaudeCode, true, windows)];
        assert_eq!(at(&claude(&[("Session", 0.97, 10), ("Week", 0.4, 90)]), HarnessId::ClaudeCode), None);
        assert_eq!(at(&claude(&[("Session", 1., 10), ("Week", 0.4, 90)]), HarnessId::ClaudeCode), Some(10));
        assert_eq!(at(&claude(&[("Session", 1., 10), ("Week", 1., 90)]), HarnessId::ClaudeCode), Some(90));
        assert_eq!(at(&claude(&[("Session", 1., 10), ("Week Opus", 1., 90)]), HarnessId::ClaudeCode), Some(10));
        assert_eq!(at(&claude(&[("Session", 0.2, 10), ("Week Opus", 1., 90)]), HarnessId::ClaudeCode), Some(90));
        assert_eq!(at(&claude(&[("Session", 1., 10)]), HarnessId::Droid), None);
        assert_eq!(at(&[account(HarnessId::Codex, false, &[("Session", 1., 10)])], HarnessId::Codex), None);
    }

    #[test]
    fn a_model_added_to_droid_by_hand_uses_its_own_plan() {
        assert_eq!(plan_of(HarnessId::Droid, Some("custom:Claude-Opus-5.6-(Sub)-0")), HarnessId::ClaudeCode);
        assert_eq!(plan_of(HarnessId::Droid, Some("custom:GPT-6-(Sub)-1")), HarnessId::Codex);
        assert_eq!(plan_of(HarnessId::Droid, Some("claude-opus-5-6")), HarnessId::Droid);
        assert_eq!(plan_of(HarnessId::Droid, None), HarnessId::Droid);
        assert_eq!(plan_of(HarnessId::Codex, Some("claude")), HarnessId::Codex);
    }

    #[test]
    fn the_label_names_the_day_only_when_it_is_another() {
        let now = Local::now().date_naive().and_hms_opt(12, 0, 0).unwrap();
        let now = now.and_local_timezone(Local).unwrap().timestamp_millis();
        assert_eq!(label(HarnessId::ClaudeCode, now + 3_600_000, now), "Claude's limit to reset at 13:00");
        let later = label(HarnessId::Droid, now + 2 * 86_400_000, now);
        assert!(later.starts_with("Droid's limit to reset at ") && later.split(' ').count() == 7, "{later}");
    }
}
