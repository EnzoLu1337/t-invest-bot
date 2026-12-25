import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { createRatingsServer } from '../src/server.js';

const envelope = {
  status: 'success',
  errors: [],
  data: {
    pageCount: 1,
    pageNumber: 1,
    itemCount: 1,
    itemList: [{
      isin: 'RU000A10AB12',
      objectType: 'bond',
      kraName: 'Agency',
      ratingValue: 'AAA(RU)',
      releaseDate: '2026-12-01',
      ratingAction: 'assigned',
      internalNote: 'must not escape',
    }],
    internalPageToken: 'must not escape',
  },
  debug: 'must not escape',
};

async function start(search, timeoutMs) {
  const server = createRatingsServer({ search, timeoutMs });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();
  return {
    server,
    get: (isin) => fetch(`http://127.0.0.1:${port}/issues/${isin}`),
    close: () => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve())),
  };
}

const servers = new Set();
after(async () => {
  await Promise.all([...servers].map(({ close }) => close()));
});

async function withServer(search, run, timeoutMs) {
  const instance = await start(search, timeoutMs);
  servers.add(instance);
  try {
    await run(instance);
  } finally {
    servers.delete(instance);
    await instance.close();
  }
}

test('returns successful CBR envelope with only documented fields', async () => {
  await withServer(async () => envelope, async ({ get }) => {
    const response = await get('RU000A10AB12');
    assert.equal(response.status, 200);
    assert.match(response.headers.get('content-type'), /^application\/json\b/);
    assert.deepEqual(await response.json(), {
      status: 'success',
      errors: [],
      data: {
        pageCount: 1,
        pageNumber: 1,
        itemCount: 1,
        itemList: [{
          isin: 'RU000A10AB12',
          objectType: 'bond',
          kraName: 'Agency',
          ratingValue: 'AAA(RU)',
          releaseDate: '2026-12-01',
          ratingAction: 'assigned',
        }],
      },
    });
  });
});

test('rejects malformed ISIN without starting browser search or echoing input', async () => {
  let searches = 0;
  await withServer(async () => { searches += 1; return envelope; }, async ({ get }) => {
    const response = await get('ru000a10ab12');
    const body = await response.text();
    assert.equal(response.status, 400);
    assert.equal(searches, 0);
    assert.equal(body.includes('ru000a10ab12'), false);
  });
});

test('does not turn CBR challenge envelope into empty successful result', async () => {
  const challenge = { ...envelope, status: 'failure', errors: ['CAPTCHA required'], data: { ...envelope.data, itemList: [] } };
  await withServer(async () => challenge, async ({ get }) => {
    const response = await get('RU000A10AB12');
    const body = await response.text();
    assert.equal(response.status, 503);
    assert.deepEqual(JSON.parse(body), { error: 'CHALLENGE' });
    assert.equal(body.includes('CAPTCHA required'), false);
    assert.equal(body.includes('RU000A10AB12'), false);
  });
});

test('rejects malformed counts instead of fabricating CBR metadata', async () => {
  const malformed = { ...envelope, data: { ...envelope.data, itemCount: '1' } };
  await withServer(async () => malformed, async ({ get }) => {
    const response = await get('RU000A10AB12');
    assert.equal(response.status, 503);
    assert.equal((await response.text()).includes('itemCount'), false);
  });
});

test('allows only one concurrent browser search', async () => {
  let searches = 0;
  let release;
  let entered;
  const started = new Promise((resolve) => { entered = resolve; });
  const search = () => {
    searches += 1;
    entered();
    return new Promise((resolve) => { release = () => resolve(envelope); });
  };
  await withServer(search, async ({ get }) => {
    const first = get('RU000A10AB12');
    await started;
    const second = await get('RU000A10AB12');
    assert.equal(second.status, 503);
    assert.equal(searches, 1);
    release();
    assert.equal((await first).status, 200);
  });
});

test('keeps single-flight lock while timed-out search has not stopped', async () => {
  let searches = 0;
  await withServer((_isin, { signal }) => {
    searches += 1;
    signal.addEventListener('abort', () => {}, { once: true });
    return new Promise(() => {});
  }, async ({ get }) => {
    const first = await get('RU000A10AB12');
    assert.equal(first.status, 503);
    assert.deepEqual(await first.json(), { error: 'TIMEOUT' });
    const second = await get('RU000A10AB12');
    assert.equal(second.status, 503);
    assert.deepEqual(await second.json(), { error: 'BUSY' });
    assert.equal(searches, 1);
  }, 20);
});

test('releases busy state after timed-out browser operation eventually settles', async () => {
  let searches = 0;
  let finishFirst;
  await withServer(() => {
    searches += 1;
    if (searches === 1) return new Promise((resolve) => { finishFirst = () => resolve(envelope); });
    return envelope;
  }, async ({ get }) => {
    const timedOut = await get('RU000A10AB12');
    assert.equal(timedOut.status, 503);
    assert.equal((await get('RU000A10AB12')).status, 503);
    finishFirst();
    await new Promise((resolve) => setImmediate(resolve));
    assert.equal((await get('RU000A10AB12')).status, 200);
    assert.equal(searches, 2);
  }, 20);
});

test('aborts timed-out searches and returns generic 503', async () => {
  let aborted = false;
  await withServer((_isin, { signal }) => new Promise((resolve, reject) => {
    signal.addEventListener('abort', () => {
      aborted = true;
      reject(new Error('private browser failure detail'));
    }, { once: true });
  }), async ({ get }) => {
    const response = await get('RU000A10AB12');
    const body = await response.text();
    assert.equal(response.status, 503);
    assert.equal(aborted, true);
    assert.equal(body.includes('private browser failure detail'), false);
  }, 20);
});

test('search failures return only a bounded category', async () => {
  for (const code of ['private-error', 'BROWSER_START', 'NAVIGATION', 'REGISTRY_ERROR']) {
    await withServer(async () => { throw Object.assign(new Error('private-error'), { code }); }, async ({ get }) => {
      const response = await get('RU000A10AB12');
      assert.equal(response.status, 503);
      assert.deepEqual(await response.json(), { error: code === 'private-error' ? 'SEARCH_FAILED' : code });
    });
  }
});

test('accepts a verified empty response and rejects missing rows and partial pages', async () => {
  for (const [pageCount, itemCount, expected] of [[0, 0, 200], [1, 0, 200], [1, 1, 503], [2, 0, 503]]) {
    const value = { ...envelope, data: { ...envelope.data, pageCount, itemCount, itemList: [] } };
    await withServer(async () => value, async ({ get }) => {
      const response = await get('RU000A10AB12');
      assert.equal(response.status, expected);
      assert.deepEqual(await response.json(), expected === 200 ? valueWithoutDebug(value) : { error: 'INVALID_ENVELOPE' });
    });
  }
});

function valueWithoutDebug(value) {
  const { pageCount, pageNumber, itemCount, itemList } = value.data;
  return { status: 'success', errors: [], data: { pageCount, pageNumber, itemCount, itemList } };
}
