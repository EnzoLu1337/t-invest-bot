const assert = require("node:assert/strict");
const test = require("node:test");
const { acceptsStatus, createReviewState } = require("../../main/resources/static/web/review-state.js");

test("previous generations and older observations are ignored", () => {
  assert.equal(acceptsStatus(4, 5, 200, 200), false);
  assert.equal(acceptsStatus(5, 5, 100, 200), false);
  assert.equal(acceptsStatus(5, 5, 200, 200), true);
  assert.equal(acceptsStatus(5, 5, NaN, 200), false);
});

const current = { runId: 7, capturedAt: "2026-12-25T18:00:00Z", coverage: "PARTIAL" };
for (const attempt of [1, 2]) {
  test("review attempt " + attempt + " renders before status and ignores the earlier GET", async () => {
    const seen = [];
    let release;
    let count = 0;
    const state = createReviewState(path => {
      assert.equal(path, "/api/web/status");
      if (++count === 1) return new Promise(resolve => { release = resolve; });
      return Promise.resolve({ review: { runId: 7, observedAt: "2026-12-25T21:00:00+03:00", state: "BLOCKED" } });
    }, r => seen.push(r.coverage), s => seen.push(s.review.state), () => seen.push("stale"));
    const old = state.refresh();
    await state.afterReview({ ...current, attempt });
    release({ review: { observedAt: "2026-12-23T12:00:00Z", state: "UNAVAILABLE" } });
    await old;
    assert.deepEqual(seen, ["PARTIAL", "BLOCKED"]);
    assert.equal(count, 2);
  });
}

test("failed refresh or same-time previous attempt preserves the report", async () => {
  for (const load of [async () => { throw Error("offline"); },
    async () => ({review: {observedAt: current.capturedAt}}), async () => ({
    review: { observedAt: current.capturedAt, runId: 6 },
  })]) {
    const seen = [];
    const state = createReviewState(load, r => seen.push(r), () => seen.push("wrong"), () => seen.push("stale"));
    await state.afterReview(current);
    assert.deepEqual(seen, [current, "stale"]);
  }
});

test("an older POST cannot invalidate the newer status refresh or set its banner", async () => {
  const seen = [];
  let release;
  const state = createReviewState(() => new Promise(resolve => { release = resolve; }),
    r => seen.push(r.runId), s => seen.push(s.review.state), () => seen.push("stale"),
    r => seen.push("banner " + r.runId));
  const active = state.afterReview(current);
  state.afterReview({ ...current, runId: 6 });
  release({ review: { runId: 7, observedAt: current.capturedAt, state: "SUCCESS" } });
  await active;
  assert.deepEqual(seen, [7, "banner 7", "SUCCESS"]);
});

test("a completed model action reloads the budget and status without reloading the answer", async () => {
  const calls = [];
  const seen = [];
  const state = createReviewState(async path => {
    calls.push(path);
    if (path === "/api/web/cost") return { requests: 2 };
    return { review: { runId: current.runId, observedAt: current.capturedAt } };
  }, () => seen.push("report"), () => seen.push("status"), () => seen.push("stale"),
    null, data => seen.push(data.requests));
  await state.afterReview(current);
  assert.deepEqual(calls.sort(), ["/api/web/cost", "/api/web/status"]);
  assert.deepEqual(seen.sort(), [2, "report", "status"]);
});
