const assert = require("node:assert/strict");
const test = require("node:test");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const web = path.resolve(__dirname, "../../main/resources/static/web");
const scripts = Array.from(fs.readFileSync(path.join(web, "index.html"), "utf8")
  .matchAll(/<script src="\/web\/([^"]+)"/g), ([, name]) =>
  new vm.Script(fs.readFileSync(path.join(web, name), "utf8"), { filename: name }));

class Element {
  constructor(tag) {
    this.tag = tag;
    this.children = [];
    this.events = {};
    this.style = {};
    this.dataset = {};
    this.value = "";
    this.classList = { add() {}, remove() {}, toggle() {} };
  }
  appendChild(child) {
    if (this.tag === "select" && child.selected) this.value = child.value;
    this.children.push(child);
    return child;
  }
  replaceChildren(...children) { this.children = children; }
  prepend(child) { this.children.unshift(child); }
  setAttribute(name, value) { this[name] = value; }
  addEventListener(name, fn) { this.events[name] = fn; }
  click() { if (!this.disabled) return this.events.click(); }
  all() { return [this, ...this.children.flatMap(child => child.all())]; }
  get content() { return this.all().map(child => child.textContent).join(" "); }
  button(label) { return this.all().find(child => child.tag === "button" && child.textContent === label); }
  querySelector(selector) { return this.all().find(el => el.className?.split(" ").includes(selector.slice(1))); }
}

function deferred() {
  let resolve;
  const promise = new Promise(done => { resolve = done; });
  return { promise, resolve };
}

const ok = data => ({ ok: true, json: async () => data });
const accounts = [{ ref: "inc-A", label: "Первый" }, { ref: "inc-B", label: "Второй" }];
const report = (ref, total) => ({
  accountChoices: accounts, view: "summary",
  accounts: ref ? [{ accountRef: ref, complete: true, currencies: [{ currency: "RUB", total }] }] : []
});

async function openApp() {
  const panels = {};
  const document = {
    createElement: tag => new Element(tag), querySelectorAll: () => [],
    getElementById: id => panels[id] ||= new Element("section"),
  };
  const window = {
    document, Telegram: { WebApp: { initData: "synthetic", ready() {}, expand() {} } },
    addEventListener() {}, location: { hash: "" }, confirm: () => true, setTimeout: fn => fn(),
    URLSearchParams, fetch: async url => {
      return ok(url.startsWith("/api/web/income") ? report() : { state: "INITIAL" });
    },
  };
  window.window = window;
  const context = vm.createContext(window);
  for (const script of scripts) script.runInContext(context);
  await new Promise(resolve => setImmediate(resolve));
  assert.match(panels["status-text"].textContent, /Снимок обновлён/);
  function account() {
    return panels.income.all().find(el => el.tag === "select" && el.children.some(o => o.value === "inc-B"));
  }
  function apply(ref) {
    const select = account();
    select.value = ref;
    select.events.change();
    return panels.income.button("Применить").click();
  }
  return { window, panels, apply, account };
}

for (const state of ["FAILED", "RUNNING"]) {
  test("a concurrent snapshot reload cannot hide a " + state + " market refresh", async () => {
    const { window, panels } = await openApp();
    const job = deferred();
    const snapshot = deferred();
    const result = { id: "job", kind: "market", state };
    window.fetch = async url => {
      if (url === "/api/web/refresh/market") return job.promise;
      if (url === "/api/web/refresh") return ok(result);
      return snapshot.promise;
    };
    const manual = panels.market.button("Обновить рынок").click();
    assert.equal(panels.refresh.disabled, true);
    const reload = panels.refresh.click();
    job.resolve(ok(result));
    await manual;
    snapshot.resolve(ok({}));
    await reload;
    assert.match(panels["status-text"].textContent, state === "FAILED" ? /Обновление не удалось/ : /Обновление продолжается/);
    if (state === "RUNNING") assert.ok(panels.market.button("Проверить обновление · рынок"));
    assert.equal(panels.refresh.disabled, false);
  });
}

test("a failed GET after a successful source refresh retains the last valid panel and a stale notice", async () => {
  const { window, panels } = await openApp();
  window.fetch = async url => url === "/api/web/market" ? { ok: false } :
    ok({ id: "job", kind: "market", state: "SUCCESS" });
  await panels.market.button("Обновить рынок").click();
  assert.match(panels.market.content, /INITIAL/);
  assert.match(panels.market.content, /устаре/);
  assert.match(panels["status-text"].textContent, /не полностью/);
  assert.ok(panels.market.button("Обновить рынок"));
});

for (const first of ["apply", "failed apply", "snapshot", "failed snapshot"]) {
  test("a late " + first + " cannot replace the newer income account or amounts", async () => {
    const { window, panels, apply, account } = await openApp();
    const older = deferred();
    const newer = deferred();
    const refs = [];
    window.fetch = async url => {
      if (!url.startsWith("/api/web/income")) return ok({});
      const ref = new URLSearchParams(url.split("?")[1]).get("account");
      refs.push(ref);
      return ref === "inc-B" ? newer.promise : older.promise;
    };
    const fromFilter = first.endsWith("apply");
    const a = fromFilter ? apply("inc-A") : panels.refresh.click();
    const b = apply("inc-B");
    assert.deepEqual(refs, [fromFilter ? "inc-A" : null, "inc-B"]);
    newer.resolve(ok(report("inc-B", 222)));
    await b;
    older.resolve(first.startsWith("failed") ? { ok: false } : ok(report("inc-A", 111)));
    await a;
    assert.match(panels.income.content, /222,00/);
    assert.doesNotMatch(panels.income.content, /111,00|недоступен|устаре/);
    assert.equal(account().children.find(o => o.selected).value, "inc-B");
    assert.match(panels["status-text"].textContent, /Доходы обновлены/);
  });
}

test("failure of the latest income query restores the last valid account with its amounts", async () => {
  const { window, panels, apply, account } = await openApp();
  window.fetch = async () => ok(report("inc-A", 111));
  await apply("inc-A");
  window.fetch = async () => ({ ok: false });
  await apply("inc-B");
  assert.match(panels.income.content, /111,00/);
  assert.match(panels.income.content, /Не удалось/);
  assert.equal(account().value, "inc-A");
});

test("failed post-job income GET takes precedence over an older pending filter request", async () => {
  const { window, panels, apply, account } = await openApp();
  window.fetch = async () => ok(report("inc-A", 111));
  await apply("inc-A");
  const pending = deferred();
  window.fetch = async () => pending.promise;
  const old = apply("inc-B");
  window.fetch = async url => url.startsWith("/api/web/income") ? { ok: false } :
    ok({ id: "job", kind: "market", state: "SUCCESS" });
  await panels.market.button("Обновить рынок").click();
  pending.resolve(ok(report("inc-B", 222)));
  await old;
  assert.equal(account().value, "inc-A");
  assert.match(panels.income.content, /111,00/);
  assert.doesNotMatch(panels.income.content, /222,00/);
  assert.match(panels.income.content, /устаре/);
});

async function openReview(action, checkOptions, candidates = []) {
  const { window, panels } = await openApp();
  const decision = { action, accountRef: "A1", instrumentRef: "I1" };
  if (action === "REPLACE") decision.replacementInstrumentRef = "I2";
  const report = { runId: 42, status: "SUCCEEDED", decisions: [decision], checkOptions, candidates };
  window.fetch = async url => ok(url === "/api/web/review/latest" ? report : {});
  await panels.refresh.click();
  const requests = [];
  window.fetch = async (url, options) => {
    requests.push({ url, options });
    return ok({ state: "FRESH", message: "Проверка завершена", submitted: false });
  };
  return { panel: panels.review, requests };
}

test("a review without check options cannot infer a check from candidate attributes", async () => {
  const { panel } = await openReview("BUY", [], [
    { accountRef: "A1", instrumentRef: "I1", code: "SBER", attributes: { proposedLots: 3 } },
  ]);
  assert.match(panel.content, /SBER/);
  assert.equal(panel.all().filter(el => el.tag === "button" && el.textContent.startsWith("Проверить")).length, 0);
});

for (const [action, options] of [
  ["BUY", [{ decisionId: 0, leg: null, token: "opaque", label: "Проверить покупку · SBER · A1 · 3 лот." }]],
  ["REPLACE", [
    { decisionId: 0, leg: "outgoing", token: "opaque-out", label: "Проверить продажу · SBER · A1 · 3 лот." },
    { decisionId: 0, leg: "incoming", token: "opaque-in", label: "Проверить покупку · GAZP · A1 · 2 лот." },
  ]],
]) {
  test(action + " checks use each server option once without sending a proposal", async () => {
    const { panel, requests } = await openReview(action, options);
    for (const [index, option] of options.entries()) {
      const button = panel.button(option.label);
      assert.ok(button, option.label);
      assert.ok(!panel.content.includes(option.token));
      button.click();
      assert.equal(button.disabled, true);
      await new Promise(resolve => setImmediate(resolve));
      assert.equal(button.disabled, true);
      button.click();
      assert.equal(requests.length, index + 1);
      const request = requests[index];
      const suffix = option.leg ? "?leg=" + option.leg : "";
      assert.equal(request.url, "/api/web/review/42/check/0" + suffix);
      assert.equal(request.options.method, "POST");
      assert.equal(request.options.headers["X-Review-Check"], option.token);
      assert.equal(request.options.headers["X-Telegram-Init-Data"], "synthetic");
      assert.equal(request.options.body, undefined);
    }
    assert.match(panel.content, /Заявка не отправлялась/);
  });
}
