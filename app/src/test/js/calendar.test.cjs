const assert = require("node:assert/strict");
const test = require("node:test");
const { createCalendar, calendarUrl } = require("../../main/resources/static/web/calendar.js");

class Element {
  constructor(tag) {
    this.tag = tag;
    this.children = [];
    this.listeners = {};
    this.value = "";
  }
  appendChild(child) { this.children.push(child); return child; }
  replaceChildren(...children) { this.children = children; }
  addEventListener(name, callback) { this.listeners[name] = callback; }
  get content() { return [this.textContent, ...this.children.map(child => child.content)].join(" "); }
  find(check) {
    if (check(this)) return this;
    for (const child of this.children) {
      const match = child.find(check);
      if (match) return match;
    }
  }
}

function fixture(history) {
  const panel = new Element("section");
  const calls = [];
  const text = (parent, tag, value, className) => {
    const node = new Element(tag);
    node.textContent = String(value);
    node.className = className;
    return parent.appendChild(node);
  };
  const page = { state: "FRESH", accounts: [{ ref: "A1", name: "Первый" }, { ref: "A2", name: "Второй" }] };
  const ui = {
    panel, text, history, document: { createElement: tag => new Element(tag) },
    dateLabel: value => value || "Дата неизвестна", formatAmount: String,
    load: async url => { calls.push(url); return page; },
    setBusy() {}, sectionHeading() {}, manualRefreshControl() {}, metricGrid() {},
    emptyState() {}, errorState() {},
  };
  const calendar = createCalendar(ui);
  return { calendar, panel, calls, page };
}

test("all views use the same path and selected filters on apply and refresh", async () => {
  for (const view of ["calendar", "summary", "details", "history", "days", "months"]) {
    const filters = { from: "2026-12-01", through: "2026-12-24", account: "A2", instrument: "A + B",
      status: view === "calendar" ? "RECORD" : view === "history" ? "CHANGED" : "NO_LINK", assetClass: "SHARE", view };
    const history = { state: { other: true }, replaceState(value) { this.state = value; } };
    const { calendar, calls, panel, page } = fixture(history);
    calendar.render(page);
    await calendar.apply(filters);
    await calendar.load();
    const restored = fixture(history);
    restored.calendar.render(await restored.calendar.load());
    assert.equal(restored.calls[0], calls[0]);
    assert.deepEqual(history.state, { other: true, calendar: filters });
    assert.equal(restored.panel.find(node => node.name === "view").value, view === "details" ? "summary" : view);
    assert.equal(restored.panel.find(node => node.name === "account").value, "A2");
    assert.equal(calls.length, 2);
    assert.equal(calls[0], calls[1]);
    const url = new URL(calls[1], "https://example.test");
    assert.equal(url.pathname, view === "calendar" ? "/api/web/calendar" : "/api/web/dividends");
    assert.equal(url.searchParams.get("view"), view === "calendar" ? null : view);
    for (const key of ["from", "through", "account", "instrument", "status", "assetClass"]) {
      assert.equal(url.searchParams.get(key), filters[key]);
    }
    assert.equal(panel.find(node => node.name === "account").value, "A2");
    assert.equal(panel.find(node => node.name === "instrument").value, "A + B");
  }
  assert.equal(calendarUrl({ view: "calendar", account: "all" }), "/api/web/calendar");
});

test("calendar and dividend lists reveal every entry after the twentieth", async () => {
  for (const [view, field] of [["calendar", "timeline"], ["calendar", "booked"], ["summary", "dividends"], ["history", "revisions"]]) {
    const { calendar, panel, page } = fixture();
    page.accounts = [{ ref: "A1", [field]: Array.from({ length: 41 }, (_, i) =>
      ({ label: "Бумага-" + (i + 1), date: "2026-12-21", kind: "CHANGED" })) }];
    await calendar.apply({ view });
    assert.doesNotMatch(panel.content, /Бумага-21/);
    const more = () => panel.find(node => node.tag === "button" && node.content.includes("Показать ещё"));
    more().listeners.click();
    assert.match(panel.content, /Бумага-21/);
    more().listeners.click();
    assert.match(panel.content, /Бумага-41/);
    assert.equal(more(), undefined);
  }
});

test("history keeps prior and new terms, unknown fields, cancelled and missing events distinct", async () => {
  const { calendar, panel, page } = fixture();
  page.accounts = [{ ref: "A1", dividends: [{ label: "Не повторять здесь" }], revisions: [
    { label: "<TEST>", kind: "CHANGED", detectedAt: "2026-12-18T16:05:00Z",
      previousDate: "2026-12-19", currentDate: "2026-12-20",
      previousPaymentDate: "2026-12-22", currentPaymentDate: "2026-12-23",
      previousAmount: {amount: "7", currency: "RUB"}, currentAmount: {amount: "8", currency: "RUB"} },
    { label: "Отмена", kind: "CANCELLED", previousDate: "2026-12-21" },
    { label: "Нет строки", kind: "MISSING" }, { label: "Спорная", kind: "CONFLICT" },
  ] }];
  await calendar.apply({ view: "history" });
  assert.doesNotMatch(panel.content, /Не повторять здесь|CHANGED|MISSING|CANCELLED|CONFLICT/);
  assert.match(panel.content, /<TEST>/);
  assert.match(panel.content, /Было.*19\.12\.2026.*22\.12\.2026.*7 RUB/);
  assert.match(panel.content, /Стало.*20\.12\.2026.*23\.12\.2026.*8 RUB/);
  assert.match(panel.content, /18\.12\.2026.*19:05/u);
  assert.match(panel.content, /Отмена подтверждена/);
  assert.match(panel.content, /отмена не подтверждена/);
  assert.match(panel.content, /неизвестн/);
  assert.doesNotMatch(panel.content, /За выбранный период событий нет/);
});

test("summary and details share expandable payment rows without losing other accounts", async () => {
  const { calendar, panel, page } = fixture();
  calendar.render(page);
  page.accounts = [{ ref: "A2", name: "Второй", dividends: [
    { label: "TEST", recordDate: "2026-12-19", paymentDate: "2026-12-24", amount: { amount: "12", currency: "RUB" },
      lastBuy: "2026-12-18", creditDate: "2026-12-21", credit: { amount: "120", currency: "RUB" } },
  ] }];
  for (const view of ["summary", "details"]) {
    await calendar.apply({ account: "A2", view });
    const details = panel.find(node => node.tag === "details" && node.content.includes("TEST"));
    assert.equal(details.open, view === "details");
    assert.match(details.content, /12 RUB/);
    assert.match(details.content, /120 RUB/);
    assert.match(details.content, /24\.12\.2026/);
    assert.match(panel.find(node => node.name === "account").content, /Первый/);
  }
});

test("changing a view keeps account and dates and offers only relevant statuses", async () => {
  const { calendar, calls, panel, page } = fixture();
  calendar.render(page);
  const old = await calendar.load();
  function set(key, value) {
    const input = panel.find(node => node.name === key);
    input.value = value;
    (input.listeners.change || input.listeners.input)();
  }
  set("from", "2026-12-01");
  set("through", "2026-12-24");
  set("account", "A2");
  set("instrument", "TEST");
  set("status", "COUPON");
  set("view", "history");
  const status = panel.find(node => node.name === "status");
  assert.doesNotMatch(status.content, /Купон/);
  assert.match(status.content, /Изменились условия/);
  assert.equal(status.value, "all");
  await panel.find(node => node.textContent === "Применить").listeners.click();
  const url = new URL(calls.at(-1), "https://example.test");
  assert.equal(url.pathname, "/api/web/dividends");
  assert.deepEqual(Object.fromEntries(url.searchParams), {
    view: "history", from: "2026-12-01", through: "2026-12-24", account: "A2", instrument: "TEST",
  });
  calendar.render({ ...old, data: { accounts: [{ name: "Устаревший ответ" }] } });
  assert.doesNotMatch(panel.content, /Устаревший ответ/);
});

test("cancelled and disputed payments stay separate from the dated schedule", async () => {
  const { calendar, panel, page } = fixture();
  page.accounts = [{ ref: "A1", dividends: [
    { label: "TEST", availability: "CANCELLED" }, { label: "OTHER", availability: "CONFLICT" },
  ] }];
  await calendar.apply({ view: "days" });
  assert.match(panel.content, /TEST.*Отмена подтверждена/);
  assert.match(panel.content, /OTHER.*Противоречивые условия/);
  assert.doesNotMatch(panel.content, /Оценка|Зачислено/);
});
