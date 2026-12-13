import { chromium } from 'playwright-core';

const MONTHS = 'января февраля марта апреля мая июня июля августа сентября октября ноября декабря'.split(' ');
const MAX_BYTES = 2 * 1024 * 1024;

// Only the observed single-issue initial assignment layout. Never infer an issue grade from the issuer.
export function assignment({ title, dates, isins, pairs }) {
  const date = dates[0]?.match(/^(\d{1,2}) ([а-я]+) (\d{4}) года$/u);
  const month = date && MONTHS.indexOf(date[2]) + 1;
  if (dates.length !== 1 || !month || isins.length !== 1 || pairs.length !== 1) return null;
  const [issue, statement] = pairs[0];
  const isin = issue.match(/^Выпуск облигаций [^()]+ \(([A-Z]{2}[A-Z0-9]{9}\d)\) имеет статус старшего необеспеченного долга[^.]*\.$/)?.[1];
  const grade = statement.match(/^Кредитный рейтинг выпуска соответствует кредитному рейтингу [^.!?]+ и устанавливается на уровне ([A-D]{1,3}[+-]?\.ru)\.$/)?.[1];
  if (!isin || isin !== isins[0] || !grade || !/^НКР присвоило .+ и выпуску его облигаций .*кредитные рейтинги /.test(title)
    || !title.endsWith(`кредитные рейтинги ${grade}`) || /отозв|отзыв|приостанов|снизи|понизи/iu.test(title + issue + statement)) return null;
  return { isin, grade, published: `${date[3]}-${String(month).padStart(2, '0')}-${date[1].padStart(2, '0')}` };
}

export async function loadNkr(url, signal) {
  const response = await fetch(url, { redirect: 'error', signal });
  if (response.status !== 200 || !/^text\/html\s*;\s*charset=utf-8$/i.test(response.headers.get('content-type'))) {
    await response.body?.cancel();
    throw new Error('Release unavailable');
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of response.body) {
    size += chunk.length;
    if (size > MAX_BYTES) throw new Error('Release too large');
    chunks.push(chunk);
  }
  const html = new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks));
  signal.throwIfAborted();
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined, chromiumSandbox: true });
  const close = () => { void browser.close().catch(() => {}); };
  signal.addEventListener('abort', close, { once: true });
  try {
    signal.throwIfAborted();
    const context = await browser.newContext({ offline: true, javaScriptEnabled: false, serviceWorkers: 'block' });
    await context.route('**/*', route => route.abort());
    const page = await context.newPage();
    await page.setContent(html, { waitUntil: 'domcontentloaded', timeout: 5000 });
    return await page.evaluate(() => {
      const text = node => node.innerText.replace(/\s+/g, ' ').trim();
      const all = selector => [...document.querySelectorAll(selector)];
      if (document.querySelector('iframe[src*="captcha" i], [data-sitekey], [id*="captcha" i]')) throw new Error('Challenge');
      const rows = all('tr').filter(row => row.cells.length && text(row.cells[0]) === 'ISIN');
      const issues = all('.npr-left > p.npr-l-p').filter(p => text(p).startsWith('Выпуск облигаций '));
      return {
        title: document.title, dates: all('.npr-date').map(text),
        isins: rows.map(row => row.cells.length === 2 ? text(row.cells[1]) : ''),
        pairs: issues.map(p => [text(p), p.nextElementSibling?.matches('p.npr-l-p') ? text(p.nextElementSibling) : '']),
      };
    });
  } finally {
    signal.removeEventListener('abort', close);
    await browser.close();
  }
}
