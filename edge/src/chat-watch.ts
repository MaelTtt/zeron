// A phone at rest holds one request here, and hears back only when a chat it
// watches asks something, ends its turn, fails, or is gone.

import type { FieldValue, Row } from "./registry-core";
import { SESSION_STALE_MS } from "./push-notify";

export type WatchState = "asks" | "failed" | "busy" | "rest" | "gone";

/** What the phone last knew of a chat; null before it was ever told. */
export interface Seen {
  state: WatchState;
  turn: string | null;
}

export interface WatchedChat extends Seen {
  title: string;
  preview: string | null;
}

/** `news`: this is what the phone was waiting for, rather than how it happens to stand. */
export type Told = WatchedChat & { news: boolean };

/** Between two queued messages a chat looks finished too. */
export const WATCH_SETTLE_MS = 2_500;
export const WATCH_MAX_MS = 25 * 60_000;
export const WATCH_MAX_CHATS = 200;

const STATES: readonly WatchState[] = ["asks", "failed", "busy", "rest", "gone"];
const str = (v: FieldValue | undefined): string | undefined => (typeof v === "string" ? v : undefined);

export const watchedChat = (chat: Row | undefined, session: Row | undefined, seen: Seen | null, now: number): WatchedChat => {
  const fields = session === undefined || session.deleted ? {} : session.fields;
  const about = {
    turn: str(fields.lastCompletedTurn) ?? null,
    title: str(chat?.fields.title)?.trim() ?? "",
    preview: str(chat?.fields.lastMessagePreview) ?? null
  };
  const state = (): WatchState => {
    if (chat === undefined || chat.deleted || chat.fields.archived === true) return "gone";
    switch (fields.status) {
      case "errored":
        return "failed";
      case "working":
        return "busy";
      case "awaitingInput": {
        // Left behind by a computer that went away, unless the phone knows of the work it came from.
        const at = typeof fields.updatedAt === "number" ? fields.updatedAt : 0;
        return now - at <= SESSION_STALE_MS || seen?.state === "asks" || seen?.state === "busy" ? "asks" : "rest";
      }
      default:
        return fields.waiting != null ? "busy" : "rest";
    }
  };
  return { state: state(), ...about };
};

/** "settle" is a turn that ended, worth telling if the chat is still at rest a moment later. */
export const worthTelling = (seen: Seen | null, now: Seen): "now" | "settle" | null => {
  if (seen === null) return "now";
  if (now.state === "rest") return seen.turn !== now.turn || seen.state === "busy" || seen.state === "asks" ? "settle" : null;
  if (seen.state === now.state) return null;
  // Work going on is only worth a word when it means the question was answered elsewhere.
  return now.state !== "busy" || seen.state === "asks" ? "now" : null;
};

export const parseWatch = (raw: unknown): { chats: Map<string, Seen | null>; waitMs: number } | null => {
  const body = raw as { chats?: unknown; waitMs?: unknown } | null;
  if (typeof body?.chats !== "object" || body.chats === null || Array.isArray(body.chats)) return null;
  const entries = Object.entries(body.chats as Record<string, unknown>);
  if (entries.length === 0 || entries.length > WATCH_MAX_CHATS) return null;
  const chats = new Map<string, Seen | null>();
  for (const [id, value] of entries) {
    const seen = value as { state?: unknown; turn?: unknown } | null;
    const state = STATES.find((s) => s === seen?.state);
    chats.set(id, state === undefined ? null : { state, turn: typeof seen?.turn === "string" ? seen.turn : null });
  }
  const wait = typeof body.waitMs === "number" && body.waitMs >= 0 ? body.waitMs : WATCH_MAX_MS;
  return { chats, waitMs: Math.min(wait, WATCH_MAX_MS) };
};

/** One phone's held request. */
export class ChatWatch {
  private settling?: ReturnType<typeof setTimeout>;
  private ending?: ReturnType<typeof setTimeout>;
  private answer?: (chats: Record<string, Told>) => void;
  readonly answered: Promise<Record<string, Told>>;

  constructor(
    private readonly seen: Map<string, Seen | null>,
    private readonly read: (chatId: string, seen: Seen | null) => WatchedChat,
    waitMs: number
  ) {
    this.answered = new Promise((resolve) => {
      this.answer = resolve;
    });
    this.ending = setTimeout(() => this.end(), waitMs);
    this.check();
  }

  check(settled = false): void {
    if (this.answer === undefined) return;
    let settle = false;
    for (const [chatId, before] of this.seen) {
      const now = this.read(chatId, before);
      const worth = worthTelling(before, now);
      if (worth === "now" || (worth === "settle" && settled)) return this.end(settled);
      if (worth === "settle") settle = true;
      // Work starting is not told, but the next end of it then is.
      else this.seen.set(chatId, { state: now.state, turn: before?.turn ?? null });
    }
    if (!settle) {
      clearTimeout(this.settling);
      this.settling = undefined;
    } else this.settling ??= setTimeout(() => this.check(true), WATCH_SETTLE_MS);
  }

  /** Answers with how every chat stands. */
  end(settled = false): void {
    if (this.answer === undefined) return;
    clearTimeout(this.settling);
    clearTimeout(this.ending);
    const out: Record<string, Told> = {};
    for (const [chatId, before] of this.seen) {
      const now = this.read(chatId, before);
      const worth = worthTelling(before, now);
      // An end not settled yet is left for the phone's next request to find.
      const early = worth === "settle" && !settled;
      out[chatId] = { ...now, ...(early ? before : null), news: before !== null && worth !== null && !early };
    }
    this.answer(out);
    this.answer = undefined;
  }
}
