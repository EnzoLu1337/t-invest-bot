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
  assert.equal(officialTarget({ ...card, officialOrdinal: null }), null);
  assert.equal(officialTarget({ ...card, officialOrdinal: 1 }), null);
});

test("lifecycle and verdicts are readable without leaking internal identifiers", () => {
  assert.equal(lifecycle("INVALIDATED"), "Условие отмены выполнено");
  assert.equal(lifecycle("EXPIRED"), "Срок истёк");
  assert.equal(lifecycle("SANDBOX_PARTIAL"), "Песочница · частичное исполнение");
  assert.equal(lifecycle("RANDOM_CODE"), "Нет данных");
  assert.equal(actionLabel("BUY"), "Купить");
});
