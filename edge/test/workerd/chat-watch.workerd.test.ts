import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { AUTH_USER_HEADER } from "../../src/env";
import type { Op } from "../../src/registry-core";
import type { Seen, Told } from "../../src/chat-watch";

const H = { [AUTH_USER_HEADER]: "user" };
let tick = 1;
const hlc = () => `${String(tick++).padStart(13, "0")}-000000-mac`;
const session = (status: string, turn: string | null, more: Op["set"] = {}): Op => ({
  kind: "sessions",
  id: "c1",
  op: "upsert",
  hlc: hlc(),
  set: { chatId: "c1", deviceId: "mac", status, lastCompletedTurn: turn, updatedAt: Date.now(), ...more }
});
const chat = (set: Op["set"] = {}): Op => ({ kind: "chats", id: "c1", op: "upsert", hlc: hlc(), set: { title: "Fix login", ...set } });

const room = () => env.REGISTRY_ROOMS.get(env.REGISTRY_ROOMS.idFromName(crypto.randomUUID()));
async function push(stub: DurableObjectStub, ...ops: Op[]) {
  const r = await stub.fetch("https://registry/push?device=mac", { method: "POST", headers: H, body: JSON.stringify({ batch: crypto.randomUUID(), ops }) });
  expect(r.status).toBe(200);
}
function watch(stub: DurableObjectStub, seen: Seen | null, waitMs = 20_000) {
  let told = false;
  const answer = stub
    .fetch("https://registry/watch?device=phone", { method: "POST", headers: H, body: JSON.stringify({ chats: { c1: seen }, waitMs }) })
    .then((r) => r.json<{ chats: Record<string, Told> }>())
    .then((r) => {
      told = true;
      return r.chats.c1!;
    });
  return { answer, told: () => told };
}
const sleep = (ms: number) => new Promise((done) => setTimeout(done, ms));
const busy: Seen = { state: "busy", turn: null };

describe("a phone at rest", () => {
  it("is told at once how a chat it never saw stands", async () => {
    const stub = room();
    await push(stub, chat({ lastMessagePreview: "On it" }), session("working", "t1"));
    expect(await watch(stub, null).answer).toEqual({ state: "busy", turn: "t1", title: "Fix login", preview: "On it", news: false });
  });

  it("hears nothing of work going on, then that the chat asks", async () => {
    const stub = room();
    await push(stub, chat(), session("working", null));
    const phone = watch(stub, busy);
    for (let i = 0; i < 5; i++) await push(stub, session("working", null, { runningSubagents: i + 1 }), chat({ lastMessagePreview: `step ${i}` }));
    await sleep(100);
    expect(phone.told()).toBe(false);
    await push(stub, session("awaitingInput", null));
    expect((await phone.answer).state).toBe("asks");
  });

  it("hears of an end only once no queued message follows it", async () => {
    const stub = room();
    await push(stub, chat(), session("working", null));
    const phone = watch(stub, busy);
    await sleep(50);
    await push(stub, session("idle", "t1"));
    await sleep(300);
    await push(stub, session("working", "t1"));
    await sleep(3_000);
    expect(phone.told()).toBe(false);
    await push(stub, session("idle", "t2"));
    expect(await phone.answer).toMatchObject({ state: "rest", turn: "t2", news: true });
  });

  it("keeps an end for the next request when the time is up before it settled", async () => {
    const stub = room();
    await push(stub, chat(), session("idle", "t1"));
    const first = await watch(stub, busy, 300).answer;
    expect(first).toMatchObject({ state: "busy", turn: null, news: false });
    expect(await watch(stub, { state: first.state, turn: first.turn }).answer).toMatchObject({ state: "rest", news: true });
  });

  it("hears of an end that came between two requests", async () => {
    const stub = room();
    await push(stub, chat(), session("idle", "t2"));
    expect(await watch(stub, { state: "rest", turn: "t1" }).answer).toMatchObject({ state: "rest", turn: "t2" });
  });

  it("doesn't take waiting for something as an end", async () => {
    const stub = room();
    await push(stub, chat(), session("working", null));
    const phone = watch(stub, busy, 4_000);
    await push(stub, session("idle", null, { waiting: { on: [] } as never }));
    await sleep(3_000);
    expect(phone.told()).toBe(false);
    expect((await phone.answer).state).toBe("busy");
  });

  it("hears of each failure, and of a chat put away", async () => {
    const stub = room();
    await push(stub, chat(), session("errored", "t1"));
    const phone = watch(stub, { state: "failed", turn: "t1" });
    await sleep(50);
    await push(stub, session("working", "t1"));
    expect(phone.told()).toBe(false);
    await push(stub, session("errored", "t1"));
    expect((await phone.answer).state).toBe("failed");
    await push(stub, chat({ archived: true }));
    expect((await watch(stub, { state: "failed", turn: "t1" }).answer).state).toBe("gone");
  });

  it("is answered when its time is up, and holds one request at a time", async () => {
    const stub = room();
    await push(stub, chat(), session("working", null));
    const first = watch(stub, busy);
    await sleep(50);
    const second = watch(stub, busy, 200);
    expect((await first.answer).state).toBe("busy");
    expect((await second.answer).state).toBe("busy");
  });

  it("refuses a request that names no chat", async () => {
    const r = await room().fetch("https://registry/watch?device=phone", { method: "POST", headers: H, body: JSON.stringify({ chats: {} }) });
    expect(r.status).toBe(400);
  });
});
