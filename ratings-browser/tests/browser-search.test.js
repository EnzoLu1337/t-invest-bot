import assert from 'node:assert/strict';
import { test } from 'node:test';
import { browserSearchInternals, searchRatings } from '../src/browser-search.js';
import { createRatingsServer } from '../src/server.js';
import { hasCaptchaForm, hasCaptchaPayload } from '../src/captcha.js';

test('a normal search submits ISIN and accepts exact CBR search action after reordered query params', () => {
  const response = {
    url: () => 'https://ratings.cbr.ru/bitrix/services/main/ajax.php?action=searchRating&c=prr.form&mode=ajax',
    request: () => ({ method: () => 'POST' }),
  };
  assert.equal(browserSearchInternals.isSearchResponse(response), true);
});

test('consumes response rejection when submit click fails', async () => {
  let rejectResponse;
  let unhandled = false;
  const watchUnhandled = () => { unhandled = true; };
  process.on('unhandledRejection', watchUnhandled);
  const page = {
    waitForResponse: () => new Promise((_, reject) => { rejectResponse = reject; }),
    locator: () => ({ click: async () => {
      setImmediate(() => rejectResponse(new Error('response wait failed')));
      throw new Error('submit failed');
    } }),
  };
  try {
    await assert.rejects(browserSearchInternals.submitAndWaitForSearch(page, '#prrFormSubmit'), /submit failed/);
    await new Promise((resolve) => setImmediate(resolve));
    assert.equal(unhandled, false);
  } finally {
    process.off('unhandledRejection', watchUnhandled);
  }
});

test('does not launch Chromium when search signal is already aborted', async () => {
  const controller = new AbortController();
  controller.abort();
  const previousPath = process.env.CHROMIUM_PATH;
  process.env.CHROMIUM_PATH = '/definitely/missing/chromium';
  try {
    await assert.rejects(searchRatings('RU000A10AB12', { signal: controller.signal }), /aborted/i);
  } finally {
    if (previousPath === undefined) delete process.env.CHROMIUM_PATH;
    else process.env.CHROMIUM_PATH = previousPath;
  }
});

test('CAPTCHA in successful-looking envelope is treated as unavailable', async () => {
  const envelope = {
    status: 'success', errors: [],
    data: { pageCount: 0, pageNumber: 1, itemCount: 0, itemList: [] },
    captcha: true,
  };
  const server = createRatingsServer({ search: async () => envelope });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  try {
    const response = await fetch(`http://127.0.0.1:${server.address().port}/issues/RU000A10AB12`);
    assert.equal(response.status, 503);
    assert.equal((await response.text()).includes('captcha'), false);
  } finally {
    await new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
  }
});

test('browser adapter detects visible CAPTCHA form elements', async () => {
  const page = {
    locator: () => ({ evaluateAll: async () => [{ visible: true, id: 'captcha-widget' }] }),
  };
  assert.equal(await browserSearchInternals.hasVisibleCaptcha(page), true);
});

test('browser adapter rejects CAPTCHA payload even with success status', () => {
  assert.equal(hasCaptchaPayload({ status: 'success', errors: [], captcha: true, data: { itemList: [] } }), true);
});

test('unrelated responses cannot supply rating data', () => {
  const url = 'https://ratings.cbr.ru/bitrix/services/main/ajax.php?action=searchRating&c=prr.form&mode=ajax';
  for (const [address, method] of [[url, 'GET'], [url.replace('ratings.cbr.ru', 'example.com'), 'POST'],
    [url.replace('searchRating', 'searchObjectHistory'), 'POST']]) {
    assert.equal(browserSearchInternals.isSearchResponse({ url: () => address, request: () => ({ method: () => method }) }), false);
  }
});

test('browser adapter rejects other origins and keeps Chromium sandbox enabled', () => {
  assert.equal(browserSearchInternals.isCbrOrigin('https://example.com/resource'), false);
  assert.equal(browserSearchInternals.isCbrOrigin('https://ratings.cbr.ru/page'), true);
  assert.deepEqual(browserSearchInternals.launchOptions('/usr/bin/chromium'), {
    headless: true,
    executablePath: '/usr/bin/chromium',
    chromiumSandbox: true,
    args: [],
  });
});

test('browser adapter uses required CBR form selectors', () => {
  assert.equal(browserSearchInternals.SELECTORS.isin, 'input[name="isin"]');
  assert.equal(browserSearchInternals.SELECTORS.submit, '#prrFormSubmit');
});

test('blocked navigation and search never become an empty response', () => {
  for (const stage of ['NAVIGATION', 'SEARCH_FAILED']) {
    for (const status of [403, 429, 500]) {
      assert.throws(() => browserSearchInternals.checkResponse({ status: () => status, ok: () => false }, stage),
        { code: status === 500 ? stage : 'CHALLENGE' });
    }
  }
});

test('registry application errors stay distinct from transport, challenges and missing rows', () => {
  const check = browserSearchInternals.checkSearchResult;
  for (const payload of [
    { status: 'error', data: null, errors: [{ code: 0, message: 'Array' }] },
    { status: 'error' }, { status: 'failure' }, { status: 'success', errors: ['private'] },
  ]) assert.throws(() => check(payload), { code: 'REGISTRY_ERROR' });
  assert.throws(() => check({ status: 'error', errors: ['captcha'] }), { code: 'CHALLENGE' });
  const result = { status: 'success', errors: [], data: { itemList: [] } };
  assert.equal(check(result), result);
});

test('a generic CBR rejection remains a failed search even when the form renders its no-results message', async () => {
  // The public page uses the same notice for an empty list and a rejected search.
  const rejected = { status: 'error', data: null, errors: [{ code: 0, message: 'Array', customData: null }] };
  const server = createRatingsServer({ search: async () => browserSearchInternals.checkSearchResult(rejected) });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  try {
    const response = await fetch(`http://127.0.0.1:${server.address().port}/issues/RU000A10AB19`);
    assert.equal(response.status, 503);
    assert.deepEqual(await response.json(), { error: 'REGISTRY_ERROR' });
  } finally {
    await new Promise(resolve => server.close(resolve));
  }
});
