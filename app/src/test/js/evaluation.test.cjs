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

test("direction, relative performance and observed sandbox difference use separate samples", (t) => {
  const { create } = require("../../main/resources/static/web/evaluation.js");
  const element = () => ({ appendChild() {}, replaceChildren() {}, style: {} });
  const doc = global.document;
  global.document = { createElement: element };
  t.after(() => { if (doc === undefined) delete global.document; else global.document = doc; });
  const output = [];
  create({
    panels: { evaluation: element() },
    evaluationView: { instrument: "all", action: "all", status: "all" },
    filterBar() {}, filterOptions: values => values,
    text: (_, __, value) => output.push(value),
    metricGrid() {}, sectionHeading() {}, formatPercent: x => x ?? "—", formatAmount: String,
  }).renderEvaluation({ from: day, through: day, total: 4, ready: 3, unverifiedUnits: 1,
    forecastExcess: "-0.01", hits: 1, hitSamples: 2, hitRate: "0.5", benchmarkHits: 0, benchmarkSamples: 2, benchmarkHitRate: "0",
    noEntry: 1, sandboxPriceSamples: 1, sandboxPriceAdvantageRub: "-25",
    recommendations: [
      { code: "TEST", action: "SELL", currentStatus: "EXECUTED", forecastReturn: "0.02", hit: true,
        benchmarkHit: false, sandboxPriceAdvantageRub: "-25" },
      { code: "SPLIT", action: "BUY", unverifiedUnits: true, evaluationStatus: "INSUFFICIENT_DATA" },
      { code: "WAIT", action: "BUY", currentStatus: "EXECUTED", noEntry: true, forecastReturn: "invalid" },
    ],
  });
  const text = output.join("\n");
  assert.match(text, /Среднее превышение\n-1,00 п\. п\./);
  assert.match(text, /Направление верно\n0.5 \(1\/2\)/);
  assert.match(text, /Лучше индекса\n0 \(0\/2\)/);
  assert.match(text, /Лучше индекса\nнет/);
  assert.match(text, /Недостаточно данных об исполнении в песочнице · 1/);
  assert.match(text, /На исходном счёте сделка исполнена/);
  assert.match(text, /В песочнице не подтверждены цена и дата исполнения до горизонта оценки/);
  assert.doesNotMatch(text, /invalid/);
  assert.match(text, /Не удалось сопоставить цены из-за возможного дробления · 1/);
  assert.match(text, /Нужна сверка дроблений/);
  assert.match(text, /-25 ₽/);
  assert.match(text, /без комиссий и выплат/i);
});
