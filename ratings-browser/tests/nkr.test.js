import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createRatingsServer } from '../src/server.js';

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

test('rejects ambiguous issue, missing date, withdrawal, issuer-only grade and mismatched evidence', async () => {
  for (const changes of [ { isins: [isin, isin] }, { dates: [] }, { title: 'НКР отозвало рейтинг' },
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
