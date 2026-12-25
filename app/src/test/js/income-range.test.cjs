const assert = require("node:assert/strict");
const test = require("node:test");
const { incomeQuery, setPreset } = require("../../main/resources/static/web/income-range.js");

test("preset, filter and pagination keep the same inclusive dates", () => {
  const view = { page: 6, view: "securities", account: "all", status: "all", unused: "ignored" };
  setPreset(view, 30, "2026-06-30");
  assert.equal(view.page, 1);
  view.instrument = "ABC";
  view.page = 2;
  const query = new URLSearchParams(incomeQuery(view));
  assert.deepEqual(Object.fromEntries(query), { view: "securities", page: "2", from: "2026-06-01",
    through: "2026-06-30", instrument: "ABC" });
  setPreset(view, "year", "2026-12-31");
  assert.equal(view.from, "2026-01-01");
  setPreset(view, "all", "2026-12-31");
  assert.equal(new URLSearchParams(incomeQuery(view)).has("from"), false);
  assert.equal(new URLSearchParams(incomeQuery(view)).has("through"), false);
});
