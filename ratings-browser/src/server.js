import { createServer } from 'node:http';
import { hasCaptchaPayload } from './captcha.js';

const ISSUE_FIELDS = ['isin', 'objectType', 'kraName', 'ratingValue', 'releaseDate', 'ratingAction'];
const DEFAULT_TIMEOUT_MS = 25_000;
const GENERIC_FAILURE = { error: 'Rating search unavailable' };

function validEnvelope(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  if (value.status !== 'success' || !Array.isArray(value.errors) || value.errors.length !== 0) return false;
  if (hasCaptchaPayload(value)) return false;
  const data = value.data;
  if (!data || typeof data !== 'object' || Array.isArray(data)) return false;
  if (![data.pageCount, data.pageNumber, data.itemCount].every(Number.isFinite)) return false;
  if (!Array.isArray(data.itemList)) return false;
  return data.itemList.every((item) => item && typeof item === 'object' && !Array.isArray(item)
    && ISSUE_FIELDS.every((field) => Object.hasOwn(item, field)));
}

function publicEnvelope(value) {
  return {
    status: value.status,
    errors: value.errors,
    data: {
      pageCount: value.data.pageCount,
      pageNumber: value.data.pageNumber,
      itemCount: value.data.itemCount,
      itemList: value.data.itemList.map((item) => Object.fromEntries(ISSUE_FIELDS.map((field) => [field, item[field]]))),
    },
  };
}

function reply(response, status, body) {
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' });
  response.end(JSON.stringify(body));
}

export function createRatingsServer({ search, timeoutMs = DEFAULT_TIMEOUT_MS }) {
  if (typeof search !== 'function') throw new TypeError('search must be a function');
  let searching = false;

  return createServer(async (request, response) => {
    if (request.method !== 'GET') {
      reply(response, 405, { error: 'Method not allowed' });
      return;
    }
    const match = /^\/issues\/([A-Za-z0-9]+)$/.exec(new URL(request.url, 'http://localhost').pathname);
    if (!match) {
      reply(response, 404, { error: 'Not found' });
      return;
    }
    const isin = match[1];
    if (!/^[A-Z]{2}[A-Z0-9]{9}[0-9]$/.test(isin)) {
      reply(response, 400, { error: 'Invalid ISIN' });
      return;
    }
    if (searching) {
      reply(response, 503, GENERIC_FAILURE);
      return;
    }

    searching = true;
    const controller = new AbortController();
    let timer;
    let timedOutFlag = false;
    let settled = false;
    try {
      const timedOut = new Promise((_, reject) => {
        timer = setTimeout(() => {
          timedOutFlag = true;
          controller.abort();
          reject(new Error('search deadline exceeded'));
        }, timeoutMs);
      });
      const searchResult = Promise.resolve().then(() => search(isin, { signal: controller.signal }));
      searchResult.then(() => {
        settled = true;
        if (timedOutFlag) searching = false;
      }, () => {
        settled = true;
        if (timedOutFlag) searching = false;
      });
      const value = await Promise.race([searchResult, timedOut]);
      if (!validEnvelope(value)) {
        reply(response, 503, GENERIC_FAILURE);
        return;
      }
      reply(response, 200, publicEnvelope(value));
    } catch {
      reply(response, 503, GENERIC_FAILURE);
    } finally {
      clearTimeout(timer);
      if (!timedOutFlag || settled) searching = false;
    }
  });
}
