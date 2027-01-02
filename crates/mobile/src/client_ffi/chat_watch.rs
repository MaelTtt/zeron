use zeron_client::chat_watch as core;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WatchState {
    Asks,
    Failed,
    Busy,
    Rest,
    Gone,
}

/// What was last heard of a chat; no state when it never was.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatSeen {
    pub chat_id: String,
    pub state: Option<WatchState>,
    pub turn: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChatStanding {
    pub chat_id: String,
    pub state: WatchState,
    pub turn: Option<String>,
    /// Whether this is what the request was waiting for.
    pub news: bool,
    pub title: String,
    pub preview: Option<String>,
}

impl ChatSeen {
    pub(super) fn split(self) -> (String, Option<core::ChatSeen>) {
        let turn = self.turn;
        let seen = self.state.map(|state| core::ChatSeen {
            state: match state {
                WatchState::Asks => core::WatchState::Asks,
                WatchState::Failed => core::WatchState::Failed,
                WatchState::Busy => core::WatchState::Busy,
                WatchState::Rest => core::WatchState::Rest,
                WatchState::Gone => core::WatchState::Gone,
            },
            turn,
        });
        (self.chat_id, seen)
    }
}

impl ChatStanding {
    pub(super) fn join((chat_id, told): (String, core::ChatStanding)) -> Self {
        Self {
            chat_id,
            state: match told.state {
                core::WatchState::Asks => WatchState::Asks,
                core::WatchState::Failed => WatchState::Failed,
                core::WatchState::Busy => WatchState::Busy,
                core::WatchState::Rest => WatchState::Rest,
                core::WatchState::Gone => WatchState::Gone,
            },
            turn: told.turn,
            news: told.news,
            title: told.title,
            preview: told.preview,
        }
    }
}
