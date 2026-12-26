const { test } = require("node:test");
const assert = require("node:assert/strict");
const { trackRefresh, pending, describe } = require("../../main/resources/static/web/refresh.js");

const waiting = { id: "new", kind: "market", state: "QUEUED" };
const success = { ...waiting, state: "SUCCESS" };
const noop = async () => {};

test("cooldown and unavailable responses never reuse an old successful refresh", async () => {
  for (const state of ["FAILED", "UNAVAILABLE"]) {
    const job = { ...waiting, state, id: "cooldown" };
    assert.deepEqual(await trackRefresh("market", () => job, assert.fail, noop), job);
  }
  assert.equal((await trackRefresh("market", () => ({ ...waiting, kind: "portfolio" }), assert.fail, noop)).state, "BUSY");
});

test("polling timeout leaves the original job available for rechecking", async () => {
  let polls = 0;
  const running = await trackRefresh("market", () => waiting, () => {
    polls++;
    return { ...waiting, state: "RUNNING" };
  }, noop);
  assert.equal(polls, 30);
  assert.equal(pending(running), true);
  assert.notEqual(describe(running), describe(success));
  assert.deepEqual(await trackRefresh("market", () => running, () => success, noop), success);
});

test("only the exact job may complete or report a partial refresh", async () => {
  for (const stale of [{ id: "old" }, { kind: "portfolio" }]) {
    const result = await trackRefresh("market", () => waiting, () => ({ ...success, ...stale }), noop);
    assert.equal(result.state, "SUPERSEDED");
  }
  const partial = { ...waiting, state: "PARTIAL", warnings: ["partial"] };
  assert.deepEqual(await trackRefresh("market", () => waiting, () => partial, noop), partial);
  assert.equal((await trackRefresh("market", () => waiting, assert.fail, noop, () => false)).state, "SUPERSEDED");
  await assert.rejects(trackRefresh("market", () => waiting, () => Promise.reject(new Error("network")), noop));
});
