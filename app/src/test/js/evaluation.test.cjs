const test = require("node:test");
const assert = require("node:assert/strict");
const { issueOptions, officialTarget, lifecycle, actionLabel } = require("../../main/resources/static/web/evaluation.js");

const day = "2026-12-01";
const options = [
  { number: 1, kind: "WATCH", date: day, code: "SBER" },
  { number: 5, kind: "RECOMMENDATION", date: day, code: "GAZP" },
];

test("sparse official ordinals remain scoped to one issue, including empty issues", () => {
  assert.deepEqual(issueOptions(options, day).map(item => item.number), [1, 5]);
  assert.deepEqual(issueOptions(options, "2026-12-02"), []);
  assert.deepEqual(issueOptions([], ""), []);
  assert.deepEqual(issueOptions([...options, { ...options[1], number: 3 }], "").map(row => row.number), [1, 5]);
});

test("only attributed official trades link to their matching dated explanation", () => {
  const card = { issuedDate: day, officialOrdinal: 5, code: "GAZP" };
  assert.deepEqual(officialTarget(card), { number: 5, date: day, code: "GAZP" });
  assert.equal(officialTarget({ ...card, currentStatus: "OBSERVATION", action: "WATCH" }), null);
  assert.equal(officialTarget({ ...card, officialOrdinal: null }), null);
  assert.equal(officialTarget({ ...card, officialOrdinal: 1 }), null);
});

test("lifecycle and verdicts are readable without leaking internal identifiers", () => {
  assert.equal(lifecycle("OBSERVATION"), "Наблюдение");
  assert.equal(lifecycle("BLOCKED"), "Заблокирована");
  assert.equal(lifecycle("INVALIDATED"), "Условие отмены выполнено");
  assert.equal(lifecycle("EXPIRED"), "Срок истёк");
  assert.equal(lifecycle("SANDBOX_PARTIAL"), "Песочница · частичное исполнение");
  assert.equal(lifecycle("RANDOM_CODE"), "Нет данных");
  assert.equal(actionLabel("BUY"), "Купить");
});

test("watch cards separate comparative facts and never suggest an execution or a return", (t) => {
  const { create } = require("../../main/resources/static/web/evaluation.js");
  const element = () => ({ appendChild() {}, replaceChildren() {}, style: {} });
  const doc = global.document;
  global.document = { createElement: element };
  t.after(() => { if (doc === undefined) delete global.document; else global.document = doc; });
  const output = [];
  let statuses;
  const ui = create({
    panels: { evaluation: element() },
    evaluationView: { instrument: "all", action: "all", status: "Наблюдение" },
    filterBar: (_, __, filters) => { statuses = filters[2].options; },
    filterOptions: values => values,
    text: (_, __, value) => output.push(value),
    metricGrid() {}, sectionHeading() {}, formatPercent: () => "—",
    emptyState: () => assert.fail("the observation filter must keep the card"),
  });
  const own = { id: "F1", label: "Доходность", displayValue: "10 %", date: day, sourceLabel: "MOEX" };
  ui.renderEvaluation({ from: day, through: day, total: 0, recommendations: [{
    code: "TEST", action: "WATCH", currentStatus: "OBSERVATION", policyBlocks: ["REVIEW_ACTION"],
    supportingFacts: [own], comparisonFacts: [{ ...own, id: "F2", instrumentCode: "<PEER>", displayValue: "12 %" }],
    contextFacts: [{ ...own, id: "F3", label: "Портфель" }],
  }, { code: "NO", action: "SELL", currentStatus: "BLOCKED", policyBlocks: ["EVIDENCE"] }] });
  assert.deepEqual(statuses, ["Наблюдение", "Заблокирована"]);
  const text = output.join("\n");
  assert.match(text, /По этой бумаге/);
  assert.match(text, /Общие показатели/);
  assert.match(text, /Для сравнения/);
  assert.ok(text.indexOf("<PEER>") > text.indexOf("Для сравнения"));
  assert.match(text, /12 %/);
  assert.match(text, /MOEX/);
  assert.doesNotMatch(text, /REVIEW_ACTION|Sandbox|Исполнение|Заблокирована|Доходность рекомендации/);
});
