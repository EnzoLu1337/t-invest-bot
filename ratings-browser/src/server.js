import { createServer } from 'node:http';
import { assignment } from './nkr.js';
import { hasCaptchaPayload } from './captcha.js';

const ISSUE_FIELDS = ['isin', 'objectType', 'kraName', 'ratingValue', 'releaseDate', 'ratingAction'];
const DEFAULT_TIMEOUT_MS = 25_000;
function safeFailure(code) {
  const known = ['BUSY', 'BROWSER_START', 'NAVIGATION', 'CHALLENGE', 'REGISTRY_ERROR', 'TIMEOUT', 'INVALID_ENVELOPE'];
  return { error: known.includes(code) ? code : 'SEARCH_FAILED' };
}

function validEnvelope(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  if (value.status !== 'success' || !Array.isArray(value.errors) || value.errors.length !== 0) return false;
  const data = value.data;
  if (!data || typeof data !== 'object' || Array.isArray(data)) return false;
  if (!Array.isArray(data.itemList) || data.itemCount !== data.itemList.length || data.itemCount > 25) return false;
  if (data.pageNumber !== 1 || !(data.pageCount === 1 || (data.itemCount === 0 && data.pageCount === 0))) return false;
  return data.itemList.every((item) => item && typeof item === 'object' && !Array.isArray(item)
    && ISSUE_FIELDS.every((field) => typeof item[field] === 'string'));
}

function publicEnvelope(value) {
  return {
    status: value.status,
    errors: value.errors,
    data: {
      pageCount: value.data.pageCount,
      pageNumber: value.data.pageNumber,
      itemCount: value.data.itemCount,
      itemList: value.data.itemList.map(item => {
        const row = Object.fromEntries(ISSUE_FIELDS.map(field => [field, item[field]]));
        if (typeof item.releaseUrl === 'string' && /^https:\/\/ratings\.ru\/ratings\/press-releases\/[a-zA-Z0-9-]{1,100}\/$/.test(item.releaseUrl)) {
          row.releaseUrl = item.releaseUrl;
        }
        return row;
      }),
    },
  };
}

function reply(response, status, body) {
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' });
  response.end(JSON.stringify(body));
}

export function createRatingsServer({ search, loadNkr, timeoutMs = DEFAULT_TIMEOUT_MS }) {
  if (typeof search !== 'function') throw new TypeError('search must be a function');
  let searching = false;

  return createServer(async (request, response) => {
    if (request.method !== 'GET') {
      reply(response, 405, { error: 'Method not allowed' });
      return;
    }
    const match = /^\/issues\/([A-Za-z0-9]+)$/.exec(new URL(request.url, 'http://localhost').pathname);
    const nkr = /^\/nkr\/([A-Za-z0-9-]{1,100})$/.exec(request.url);
    if (!match && !nkr) {
      reply(response, 404, { error: 'Not found' });
      return;
    }
    const isin = match?.[1];
    if (!nkr && !/^[A-Z]{2}[A-Z0-9]{9}[0-9]$/.test(isin)) {
      reply(response, 400, { error: 'Invalid ISIN' });
      return;
    }
    if (searching) {
      reply(response, 503, safeFailure('BUSY'));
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
      const searchResult = Promise.resolve().then(async () => {
        if (!nkr) return search(isin, { signal: controller.signal });
        const url = `https://ratings.ru/ratings/press-releases/${nkr[1]}/`;
        return assignment(await loadNkr(url, controller.signal));
      });
      searchResult.then(() => {
        settled = true;
        if (timedOutFlag) searching = false;
      }, () => {
        settled = true;
        if (timedOutFlag) searching = false;
      });
      const value = await Promise.race([searchResult, timedOut]);
      if (!nkr && hasCaptchaPayload(value)) {
        reply(response, 503, safeFailure('CHALLENGE'));
        return;
      }
      if (nkr ? !value : !validEnvelope(value)) {
        reply(response, 503, safeFailure('INVALID_ENVELOPE'));
        return;
      }
      reply(response, 200, nkr ? value : publicEnvelope(value));
    } catch (error) {
      reply(response, 503, safeFailure(timedOutFlag ? 'TIMEOUT' : error?.code));
    } finally {
      clearTimeout(timer);
      if (!timedOutFlag || settled) searching = false;
    }
  });
}
