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

test("selection keeps every account choice and never replaces an expired reference with all accounts", () => {
  const { accountOptions, gapText } = require("../../main/resources/static/web/income-view.js");
  const data = {
    accountChoices: [{ ref: "inc-A", label: "Main · 1" }, { ref: "inc-B", label: "Main · 2" }],
    accounts: [{ name: "Main", accountRef: "inc-B" }]
  };
  assert.deepEqual(accountOptions(data, "inc-B").map(o => o.value), ["all", "inc-A", "inc-B"]);
  const missing = accountOptions(data, "inc-removed").at(-1);
  assert.equal(missing.value, "inc-removed");
  assert.match(missing.label, /недоступен/);
  const state = { account: "inc-B", page: 4, from: "2026-04-04", through: "2026-05-04" };
  assert.equal(new URLSearchParams(incomeQuery(state)).get("account"), "inc-B");
  assert.equal(gapText({ date: "2026-04-04", instrument: "ABC", measure: "Переоценка",
    reason: "Нет котировки", action: "Обновите рынок" }),
    "2026-04-04 · ABC · Переоценка · Нет котировки · Обновите рынок");
});

test("suggestions require explicit selection and leave filters intact", () => {
  const { setVerifiedRange } = require("../../main/resources/static/web/income-range.js");
  const state = { account: "inc-B", page: 4, from: "2026-04-04", through: "2026-05-04", instrument: "ABC" };
  setVerifiedRange(state, { from: "2026-04-21", through: "2026-04-30" });
  assert.deepEqual(state, { account: "inc-B", page: 1, from: "2026-04-21", through: "2026-04-30", instrument: "ABC" });
});

test("income rendering keeps original dates, separates evidence and requests a new interval only on click", async () => {
  const { render } = require("../../main/resources/static/web/income-view.js");
  const range = require("../../main/resources/static/web/income-range.js");
  class Element {
    constructor() { this.children = []; this.events = {}; }
    replaceChildren() { this.children = []; }
    appendChild(child) { this.children.push(child); }
    addEventListener(type, fn) { this.events[type] = fn; }
    all() { return [this].concat(this.children.flatMap(child => child.all())); }
  }
  const container = new Element();
  const state = { from: "2026-04-04", through: "2026-04-30", account: "inc-B", page: 1, view: "summary" };
  const data = { ...state, accountChoices: [{ ref: "inc-B", label: "Main" }], accounts: [{
    name: "Main", accountRef: "inc-B", complete: false,
    currencies: [{ currency: "RUB", total: null, knownSubtotal: "8", snapshotResult: "6" }],
    gaps: [{ date: "2026-04-04", instrument: "ABC", measure: "Переоценка", reason: "Нет котировки", action: "Обновите рынок" }],
    suggested: { from: "2026-04-20", through: "2026-04-30" }
  }] };
  const noop = () => {};
  const requests = [];
  render(data, {
    document: { createElement: () => new Element() }, container, state, range, formatAmount: String,
    text(parent, tag, value) { const el = new Element(); el.textContent = value; parent.appendChild(el); return el; },
    sectionHeading: noop, metricGrid: noop, setBusy: noop, setStatus: noop, filterOptions: () => [],
    loadIncome() { requests.push(range.incomeQuery(state)); return Promise.resolve(data); },
    errorState() { assert.fail("render failed"); }
  });
  assert.equal(requests.length, 0);
  assert.equal(state.from, "2026-04-04");
  const elements = container.all();
  const labels = elements.map(e => e.textContent).join(" ");
  assert.match(labels, /Известная часть 8/);
  assert.match(labels, /Результат по снимкам 6/);
  assert.doesNotMatch(labels, /Итог по операциям 0/);
  assert.match(labels, /ABC · Переоценка · Нет котировки · Обновите рынок/);
  await elements.find(e => e.textContent?.includes("2026-04-20") && e.events.click).events.click();
  assert.equal(requests.length, 1);
  assert.equal(new URLSearchParams(requests[0]).get("from"), "2026-04-20");
});
