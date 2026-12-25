import { chromium } from 'playwright-core';
import { hasCaptchaForm, hasCaptchaPayload } from './captcha.js';

const CBR_ORIGIN = 'https://ratings.cbr.ru';
const SEARCH_PATH = '/bitrix/services/main/ajax.php';
const SELECTORS = {
  disclaimer: '#btnDisclaimer',
  isin: 'input[name="isin"]',
  submit: '#prrFormSubmit',
  captcha: 'iframe[src*="captcha" i], [id*="captcha" i], [class*="captcha" i], [data-sitekey]',
};

async function hasVisibleCaptcha(page) {
  const nodes = await page.locator(SELECTORS.captcha).evaluateAll((elements) => elements.map((node) => {
    const style = getComputedStyle(node);
    return {
      visible: style.display !== 'none' && style.visibility !== 'hidden' && node.getBoundingClientRect().width > 0,
    };
  }));
  return hasCaptchaForm(nodes);
}

function launchOptions(executablePath) {
  return { headless: true, executablePath, chromiumSandbox: true, args: [] };
}

function isCbrOrigin(url) {
  return new URL(url).origin === CBR_ORIGIN;
}

function isSearchResponse(response) {
  const url = new URL(response.url());
  return url.origin === CBR_ORIGIN
    && url.pathname === SEARCH_PATH
    && url.searchParams.get('mode') === 'ajax'
    && url.searchParams.get('c') === 'prr.form'
    && url.searchParams.get('action') === 'searchRating'
    && response.request().method() === 'POST';
}

async function submitAndWaitForSearch(page, selector) {
  const responsePromise = page.waitForResponse(isSearchResponse, { timeout: 20_000 });
  responsePromise.catch(() => {});
  await page.locator(selector).click({ timeout: 5_000 });
  return responsePromise;
}

class SearchFailure extends Error {
  constructor(code) {
    super(code);
    this.code = code;
  }
}

function checkResponse(response, stage) {
  if ([403, 429].includes(response?.status())) throw new SearchFailure('CHALLENGE');
  if (!response?.ok()) throw new SearchFailure(stage);
}

function checkSearchResult(value) {
  if (hasCaptchaPayload(value)) throw new SearchFailure('CHALLENGE');
  if (value?.status === 'error' || value?.status === 'failure' || value?.errors?.length) {
    throw new SearchFailure('REGISTRY_ERROR');
  }
  return value;
}

export const browserSearchInternals = { checkSearchResult, checkResponse, isSearchResponse, submitAndWaitForSearch, launchOptions, isCbrOrigin, SELECTORS, hasVisibleCaptcha };

export async function searchRatings(isin, { signal } = {}) {
  if (signal?.aborted) throw new Error('search aborted');
  let browser;
  let stage = 'BROWSER_START';
  try {
    const executablePath = process.env.CHROMIUM_PATH || undefined;
    browser = await chromium.launch(launchOptions(executablePath));
    const context = await browser.newContext();
    const page = await context.newPage();
    await page.route('**/*', async (route) => {
      if (!isCbrOrigin(route.request().url())) {
        await route.abort();
      } else {
        await route.continue();
      }
    });
    const closeOnAbort = () => { void context.close().catch(() => {}); };
    signal?.addEventListener('abort', closeOnAbort, { once: true });
    if (signal?.aborted) closeOnAbort();
    try {
      if (signal?.aborted) throw new Error('search aborted');
      stage = 'NAVIGATION';
      checkResponse(await page.goto(CBR_ORIGIN, { waitUntil: 'domcontentloaded', timeout: 20_000 }), stage);
      const disclaimer = page.locator(SELECTORS.disclaimer);
      if (await disclaimer.isVisible().catch(() => false)) await disclaimer.click({ timeout: 2_000 });
      if (await hasVisibleCaptcha(page)) throw new SearchFailure('CHALLENGE');
      stage = 'SEARCH_FAILED';
      const input = page.locator(SELECTORS.isin);
      await input.waitFor({ state: 'visible', timeout: 10_000 });
      await input.fill(isin);
      const response = await submitAndWaitForSearch(page, SELECTORS.submit);
      checkResponse(response, stage);
      if (await hasVisibleCaptcha(page)) throw new SearchFailure('CHALLENGE');
      const value = await response.json().catch(() => { throw new SearchFailure('INVALID_ENVELOPE'); });
      return checkSearchResult(value);
    } finally {
      signal?.removeEventListener('abort', closeOnAbort);
      await context.close().catch(() => {});
    }
  } catch (error) {
    if (error instanceof SearchFailure) throw error;
    throw new SearchFailure(signal?.aborted || error?.name === 'TimeoutError' ? 'TIMEOUT' : stage);
  } finally {
    await browser?.close().catch(() => {});
  }
}
