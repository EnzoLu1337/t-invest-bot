import { chromium } from 'playwright-core';

const MONTHS = 'января февраля марта апреля мая июня июля августа сентября октября ноября декабря'.split(' ');
const MAX_BYTES = 2 * 1024 * 1024;

// Cross-check the issue-only headline, lead, ISIN table and adjacent rationale.
function issueOnlyGrade(title, lead, isin, [issue, next, following]) {
  const match = title.match(/^НКР присвоило выпуску биржевых облигаций ((?:ПАО|АО|ООО) «[^«»()]{1,120}») серии ([А-ЯA-Z0-9-]{1,32}) кредитный рейтинг ((?:AAA|AA?[+-]?|B{1,3}[+-]?|CCC[+-]?|CC?|D)\.ru)$/u);
  if (!match || !/^[A-Z]{2}[A-Z0-9]{9}\d$/.test(isin)) return null;
  const [, issuer, series, grade] = match;
  const subject = issuer + ' серии ' + series + ' (' + isin + ')';
  const prefix = 'Рейтинговое агентство НКР присвоило выпуску биржевых облигаций ' + subject + ' на ';
  const suffix = ' кредитный рейтинг ' + grade + '.';
  if (!lead?.startsWith(prefix) || !lead.endsWith(suffix)) return null;
  const amount = lead.slice(prefix.length, -suffix.length);
  if (!/^(?:сумму )?\d+(?:,\d+)? (?:млн|млрд) (?:руб\.|рублей)$/u.test(amount)) return null;

  const debt = 'Выпуск облигаций ' + subject + ' имеет статус старшего необеспеченного долга' +
    ', по нему не предусмотрены корректировки за субординацию и обеспечение.';
  const note = 'По мнению НКР, указанный выпуск не ухудшает финансовое положение эмитента и не оказывает влияния на его кредитный рейтинг.';
  // The note can be part of the issue paragraph or its immediate sibling. Never skip arbitrary text.
  const joined = issue === debt + ' ' + note;
  if (!joined && !(issue === debt && next === note)) return null;
  const statement = joined ? next : following;
  const expected = 'выпуска соответствует кредитному рейтингу ' + issuer + ' и устанавливается на уровне ' + grade + '.';
  return statement === 'Кредитный рейтинг ' + expected || statement === 'Кредитный рейтинг указанного ' + expected ? grade : null;
}

export function assignment({ title, dates, isins, pairs, lead }) {
  const date = dates[0]?.match(/^(\d{1,2}) ([а-я]+) (\d{4}) года$/u);
  const month = date && MONTHS.indexOf(date[2]) + 1;
  if (dates.length !== 1 || !month || isins.length !== 1 || pairs.length !== 1) return null;
  const published = [date[3], String(month).padStart(2, '0'), date[1].padStart(2, '0')].join('-');
  const timestamp = Date.parse(published);
  if (!Number.isFinite(timestamp) || new Date(timestamp).toISOString().slice(0, 10) !== published) return null;
  const [issue, statement] = pairs[0];
  if (/отозв|отзыв|приостанов|снизи|понизи/iu.test(title + issue + statement)) return null;
  if (title.startsWith('НКР присвоило выпуску ')) {
    const grade = issueOnlyGrade(title, lead, isins[0], pairs[0]);
    return grade ? { isin: isins[0], grade, published } : null;
  }
  const isin = issue.match(/^Выпуск облигаций [^()]+ \(([A-Z]{2}[A-Z0-9]{9}\d)\) имеет статус старшего необеспеченного долга[^.]*\.$/)?.[1];
  const grade = statement.match(/^Кредитный рейтинг выпуска соответствует кредитному рейтингу [^.!?]+ и устанавливается на уровне ([A-D]{1,3}[+-]?\.ru)\.$/)?.[1];
  if (!isin || isin !== isins[0] || !grade || !/^НКР присвоило .+ и выпуску его облигаций .*кредитные рейтинги /.test(title)
    || !title.endsWith(`кредитные рейтинги ${grade}`)) return null;
  return { isin, grade, published };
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
      const paragraphs = all('.npr-left > p.npr-l-p');
      const issues = paragraphs.filter(p => text(p).startsWith('Выпуск облигаций '));
      const leads = paragraphs.filter(p => text(p).startsWith('Рейтинговое агентство НКР присвоило '));
      const lead = leads.length === 1 && leads[0] === paragraphs[0] &&
        leads[0].parentElement === issues[0]?.parentElement && leads[0].parentElement === rows[0]?.closest('.npr-left')
        ? text(leads[0]) : null;
      const nextParagraph = p => p?.nextElementSibling?.matches('p.npr-l-p') ? p.nextElementSibling : null;
      return {
        title: document.title.replace(/\s+/g, ' ').trim(), dates: all('.npr-date').map(text), lead,
        isins: rows.map(row => row.cells.length === 2 ? text(row.cells[1]) : ''),
        pairs: issues.map(p => {
          const next = nextParagraph(p);
          const following = nextParagraph(next);
          return [text(p), next ? text(next) : '', following ? text(following) : ''];
        }),
      };
    });
  } finally {
    signal.removeEventListener('abort', close);
    await browser.close();
  }
}
