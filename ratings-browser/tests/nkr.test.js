import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createRatingsServer } from '../src/server.js';
import { assignment } from '../src/nkr.js';

const releaseUrl = 'https://ratings.ru/ratings/press-releases/Example-RA-130726/';
const isin = 'RU0000000011';
const row = { isin, objectType: 'TBND', kraName: 'ООО "НКР"', ratingValue: 'A+.ru',
  releaseDate: '13.07.2026', ratingAction: 'NW', releaseUrl, confirmed: true };
const page = {
  title: 'НКР присвоило АО «Пример» и выпуску его облигаций кредитные рейтинги A+.ru',
  dates: ['13 июля 2026 года'], isins: [isin],
  pairs: [[`Выпуск облигаций АО «Пример» серии 01 (${isin}) имеет статус старшего необеспеченного долга.`,
    'Кредитный рейтинг выпуска соответствует кредитному рейтингу АО «Пример» и устанавливается на уровне A+.ru.']],
};

const singleIssue = {
  ...page,
  title: 'НКР присвоило выпуску биржевых облигаций АО «Пример» серии БО-П04 кредитный рейтинг A+.ru',
  lead: `Рейтинговое агентство НКР присвоило выпуску биржевых облигаций АО «Пример» серии БО-П04 (${isin}) на 5 млрд рублей кредитный рейтинг A+.ru.`,
  pairs: [[
    `Выпуск облигаций АО «Пример» серии БО-П04 (${isin}) имеет статус старшего необеспеченного долга, по нему не предусмотрены корректировки за субординацию и обеспечение. По мнению НКР, указанный выпуск не ухудшает финансовое положение эмитента и не оказывает влияния на его кредитный рейтинг.`,
    page.pairs[0][1],
  ]],
};

async function run(load, fn) {
  const server = createRatingsServer({ search: async () => ({ status: 'success', errors: [], data: {
    pageCount: 1, pageNumber: 1, itemCount: 1, itemList: [row],
  } }), loadNkr: load });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  try { await fn(path => fetch(`http://127.0.0.1:${server.address().port}${path}`)); }
  finally { await new Promise(resolve => server.close(resolve)); }
}

test('CBR passes only a release pointer and never supplies confirmation', async () => {
  await run(() => assert.fail(), async get => {
    const result = await (await get(`/issues/${isin}`)).json();
    assert.equal(result.data.itemList[0].releaseUrl, releaseUrl);
    assert.equal(result.data.itemList[0].confirmed, undefined);
  });
});

test('NKR route constructs fixed URL and returns dated issue assignment independent of CBR', async () => {
  let url;
  await run(value => { url = value; return page; }, async get => {
    const response = await get('/nkr/Example-RA-130726');
    assert.equal(response.status, 200);
    assert.equal(url, releaseUrl);
    assert.deepEqual(await response.json(), { isin, grade: 'A+.ru', published: '2026-07-13' });
  });
});

test('single issue initial assignment requires matching title, lead, ISIN table and adjacent grade', async () => {
  await run(() => singleIssue, async get => {
    const response = await get('/nkr/Example-RA-130726');
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { isin, grade: 'A+.ru', published: '2026-07-13' });
  });
});

test('one known explanatory sentence may occupy its own paragraph before the exact grade', () => {
  const [issue, grade] = singleIssue.pairs[0];
  const boundary = issue.indexOf(' По мнению');
  const note = issue.slice(boundary + 1);
  const terms = issue.slice(0, boundary);
  const explicit = grade.replace('рейтинг выпуска', 'рейтинг указанного выпуска');
  const split = {
    ...singleIssue,
    lead: singleIssue.lead.replace('на 5 млрд рублей', 'на сумму 1,1 млрд руб.'),
    pairs: [[terms, note, explicit]],
  };
  assert.deepEqual(assignment(split), { isin, grade: 'A+.ru', published: '2026-07-13' });
  for (const pairs of [
    [[terms, note, '']], [[terms, note, explicit.replace('A+.ru', 'А+.ru')]],
    [[terms, 'Изменено основание оценки.', explicit]], [[terms, note + ' Рейтинг отозван.', explicit]],
    [[terms, note, explicit.replace('АО «Пример»', 'поручителя — АО «Пример»')]],
  ]) assert.equal(assignment({ ...split, pairs }), null);
});

test('ambiguous and mismatched single issue assignments do not confirm an issue', () => {
  const { title, lead, pairs: [[issue, grade]] } = singleIssue;
  for (const changes of [
    { lead: undefined }, { lead: lead.replace('присвоило', 'подтвердило') },
    { lead: lead.replace(isin, 'RU0000000029') }, { lead: lead.replace('A+.ru', 'A.ru') },
    { lead: lead.replace('БО-П04', 'БО-П05') }, { title: title.replace('БО-П04', 'БО-П05') },
    { title: title.replace('A+.ru', 'A.ru') }, { title: title.replace('присвоило', 'отозвало') },
    { title: title.replace('A+.ru', 'ABC.ru'), lead: lead.replace('A+.ru', 'ABC.ru'),
      pairs: [[issue, grade.replace('A+.ru', 'ABC.ru')]] },
    { pairs: [[issue.replace(isin, 'RU0000000029'), grade]] }, { pairs: [[issue, '']] },
    { pairs: [[issue, grade.replace('АО «Пример»', 'АО «Другой»')]] },
    { pairs: [[issue, grade.replace('A+.ru', 'А+.ru')]] }, { pairs: [[issue, grade.replace('A+.ru', 'A.ru')]] },
    { pairs: [[issue + ' Рейтинг отозван.', grade]] }, { pairs: [[issue, grade], [issue, grade]] },
    { dates: ['31 февраля 2026 года'] }, { dates: [] }, { isins: [] }, { isins: [isin, isin] },
  ]) assert.equal(assignment({ ...singleIssue, ...changes }), null);
});

test('rejects ambiguous issue, missing date, withdrawal, issuer-only grade and mismatched evidence', async () => {
  for (const changes of [ { isins: [isin, isin] }, { dates: [] }, { dates: ['31 февраля 2026 года'] }, { title: 'НКР отозвало рейтинг' },
    { pairs: [[page.pairs[0][0], 'Кредитный рейтинг эмитента A+.ru']] }, { isins: ['RU0000000029'] },
    { pairs: [...page.pairs, ...page.pairs] }, { title: page.title.replace('A+.ru', 'B.ru') },
    { pairs: [[page.pairs[0][0], page.pairs[0][1] + ' Рейтинг отозван.']] } ]) {
    await run(() => ({ ...page, ...changes }), async get => {
      assert.equal((await get('/nkr/Example-RA-130726')).status, 503);
    });
  }
});

test('only exact release slugs reach the reader', async () => {
  let calls = 0;
  await run(() => { calls++; return page; }, async get => {
    for (const path of ['/nkr/foo%2Fbar', '/nkr/https://example.org', '/nkr/foo?url=other', '/nkr/foo.html']) {
      assert.equal((await get(path)).status, 404);
    }
  });
  assert.equal(calls, 0);
});
