# Market data (MOEX ISS, Bank of Russia)

Facts verified against the live services on 2026-11-01. Re-verify before relying on anything not listed here.

## MOEX ISS (`https://iss.moex.com`, no key)

- T-API `classCode` equals the MOEX board: TQBR, TQTF (shares/funds), TQOB, TQCB, TQIR (bonds). Indices: board
  `SNDX`, except MCFTR, MOEXIT, MOEXRE on `RTSI`. MOEXTL is discontinued (history ends 2026-03-19).
- MOEX's 2026-06-22 board consolidation maps RUB fund boards TQTF/TQIF to TQBR, not to SPBRU
  (`https://www.moex.com/n99974`, `https://www.moex.com/media/version-2026-2.pdf`, p. 5). On 2026-12-14
  T-Invest `GetInstrumentBy` matched ISIN, position UID and asset UID, but not FIGI or instrument UID,
  for GOLD, OBLG and TPAY across TQTF/TQBR. A board change is not a sale or a change of unit count.
- `SPBRU` is not a supported MOEX board. `TRUR@` on `SPBRU` and `TRUR` on `TQTF` share ISIN and asset UID,
  but have different position UIDs and FIGIs (verified 2026-12-14). Do not infer a transfer or use the MOEX
  series as the other venue's turnover for policy checks.
- MOEX confirmed a 1:10 split for T (RU000A107UL4), trading resumed on 2026-04-17. The adjusted reference
  close for April 16 was 319.68 RUB; the lot remained one share. Do not equate the trading boundary with an
  exact depository posting time. See `https://www.moex.com/n99355` and `https://www.moex.com/n99222`.
- Use `iss.meta=off` and `iss.only=<blocks>`; a block is `{"columns": [...], "data": [[...]]}`. Read decimals from
  the JSON literal, never through `Double`.
- History: 100 rows per page; follow `history.cursor` (`INDEX`, `TOTAL`, `PAGESIZE`) with `start=`.
- `LEGALCLOSEPRICE` is the main-session close (null without trades); `CLOSE` of shares includes the evening session.
  Indices use `CLOSE`. Bonds: `ACCINT` per bond, `YIELDCLOSE` percent, `DURATION` days.
- Bond prices are percent of nominal; `bondization.json?limit=unlimited` gives coupons, amortizations, offers;
  face unit `SUR` means RUB; the redemption at maturity has `data_source=maturity`; future floater coupons have
  `value` null.
- Coupons after a put offer may also have `value` null, not only floater coupons (not yet seen in a recorded
  response: a live-check item). `BondMath` picks the horizon (the nearest offer, else the last repayment) before
  the floater check, so only coupons up to the horizon must be known.
- Amortization rows can have `value` 0: the recorded RU000A10F397 schedule has one on 2030-06-06 with
  `data_source=amortization`. The client and storage keep 0 as returned; `BondMath` and `UpcomingEvents` skip rows
  with value 0 or less. Whether 0 means unknown or zero is unverified: a live-check item.
- G-curve: `/iss/engines/stock/zcyc.json`, block `yearyields`; several `tradetime`s per day, keep the latest; empty
  on weekends. In the digest, accept yields dated today or as far back as the previous weekday (no holiday
  calendar). Keep older yields dated and marked stale in HTML, but exclude them and their evidence dates from
  the model request. Index closes still require `MarketCalendar.expectedCloseDate` for the model.
- `/iss/securities/{SECID}/dividends.json?iss.meta=off` returned HTTP 200 with only `description` and
  `boards` for SBER, SBERP, X5 and PHOR (2026-12-13). A missing expected block is not a successful empty result.
- `YIELDCLOSE` is an effective annual yield; `DURATION` is Macaulay duration in days. The bot shows modified
  duration (`D`), so it is shorter than MOEX `DURATION`/365 (RU000A10FMY2 on 2026-11-09: 781 days = 2.14 years
  Macaulay, D 1.85).
- Bond metrics are taken on the T+1 settlement date (next weekday after the snapshot trading date; MOEX holidays are
  not modelled): T-API accrued interest refers to it, and a coupon paid on it goes to the seller. Taking them on the
  trade date put RU000A10FMY2 at 17.61 % against MOEX 16.90 % the day before its coupon (verified 2026-11-09).
- Column lists go into the URI template text, not variables: ISS needs literal commas.

- `/iss/securities/{SECID}.json` description fields used by policy profiles: `EMITTER_ID`, `ISQUALIFIEDINVESTORS`,
  `TYPE`, optional `SECSUBTYPE`; structured bonds are marked by `SECSUBTYPE = Структурные облигации` and/or
  `BOND_TYPE = Структурная облигация`; mortgage bonds use `SECSUBTYPE = Облигации с ипотечным покрытием`.
- The security-info refresh stores the qualified-only flag and description type/subtype. A non-OFZ bond without
  a description or feature override has unknown features (`FEATURES_UNKNOWN` blocks BUY).
- `MarketDataSync.syncInstrument(instrument)` refreshes one candidate's market bars and bond references using the same
  locking, age, and warning behavior as collection of held instruments.

## Corporate events and news (checked 2026-12-13)

- `https://www.x5.ru/ru/investors/dividends/` serves an HTML table with separate record date, ex-date,
  T+1 last buy date, total and per-share dividends. Do not infer ex-date from record date or treat a board
  recommendation as shareholder approval. X5 robots.txt disallows `/wp-content/uploads/`.
- `https://www.phosagro.ru/investors/dividends/` serves `z-table-row` entries with separate amounts per GDR
  and per share. Its first row was H1 2025; missing recent rows do not rule out later events. The site's
  robots.txt disallows query strings and PDFs, among other paths.
- `https://www.cbr.ru/development/RSS/` lists public RSS XML: `/rss/RssNews` (site updates), `/rss/RssPress`
  (press releases) and `/rss/eventrss` (events and commentary). Items sampled had `guid`, `link` and `pubDate`.
  Distinguish publication time from event date. Cite the original page; see `https://www.cbr.ru/about/`
  for attribution, non-commercial use and specific notification requirements for structured link collections.
- `https://www.e-disclosure.ru/` and its robots.txt returned HTTP 403. Never bypass restrictions or treat a
  failed fetch as evidence that no event occurred. Public access alone does not establish reuse rights.

## Bank of Russia rating repository

- Separate opt-in `docker-compose.ratings.yml`; use no credentials, shared app volumes or published ports for the
  browser. Under Colima the default container profile failed with `No usable sandbox`; sandboxed Chromium launched
  as `pwuser` with Playwright v1.58.2's `utils/docker/seccomp_profile.json` (SHA-256
  `cc3e61cabda6bbc1e53e54d27ba4d55a9d3be829b6dd1a596f4a7b31b1cc7849`). Keep browser sandbox and TLS verification on.

- On 2026-12-13 CBR `releaseUrl` pointed to `https://ratings.ru/ratings/press-releases/` for NKR and
  `https://www.acra-ratings.ru/press-releases/` for ACRA. These are untrusted pointers, not proof.
  The isolated browser read NKR HTML; ACRA returned HTTP 403 or a protocol error. Never bypass access
  restrictions or count a blocked page as confirmation.

## Bank of Russia (`https://www.cbr.ru`, no key)

- Daily rates: `GET /scripts/XML_daily.asp?date_req=dd/MM/yyyy`, windows-1251 XML, comma decimals, `VunitRate` is RUB
  per one unit. On a non-working day the answer is dated by the rates in effect. Put the date into the template text:
  as a URI variable its slashes are encoded.
- Key rate: SOAP 1.1 `POST /DailyInfoWebServ/DailyInfo.asmx`, `SOAPAction: "http://web.cbr.ru/KeyRateXML"`; rows
  `<KR><DT>…</DT><Rate>…</Rate></KR>` newest first.
  `fromDate`/`ToDate` accept plain dates (`2026-06-01`); one row per business day (verified 2026-11-09).
- Parse XML from raw bytes with DOCTYPE declarations disallowed.

## Wiring (`app`)

- MOEX and CBR clients run on the JDK `HttpClient` (`MarketDataConfig`): connect timeout 10 s, read timeout 30 s as
  one deadline per request (Spring's `JdkClientHttpRequest` applies it to the whole exchange, body included), no
  redirects (JDK default).
- A healthy app and fresh CBR rates do not imply fresh MOEX data. On 2026-12-12 the deployed app reported
  `0 bars, 62 warnings`: all 62 MOEX requests failed TLS certificate path validation (`SSLHandshakeException`
  caused by `SunCertPathBuilderException`), leaving older observations visible. Check the sync summary and
  cause classes without exposing raw logs. From the app container, `iss.moex.com` presented `*.moex.com` via
  Russian Trusted Sub CA to Russian Trusted Root CA. OpenSSL rejected the default chain (error 19) but verified
  it and the hostname with the existing, fingerprint-checked `/tinvest/russian-trusted-root-ca.pem` alone.
  `MarketDataConfig` uses `TinvestTls.sslContext()` (JDK anchors plus this root) only for MOEX. Keep CBR on
  default JVM trust. Do not disable TLS certificate or hostname validation.
- `MarketDataSync` re-fetches bars from the last stored date inclusive. The regular G-curve and FX refresh
  starts no earlier than `today - 10 days`. After current data, each full sync also repairs up to 10 missing
  G-curve dates from stored weekday IMOEX/SNDX sessions within the 400-day lookback, never before the first
  stored curve. The in-memory cursor rotates past unavailable publications; a restart resets only the order.
  This detects absent dates, not missing tenors within a published date. FX has no historical repair pass.
- Compression is off (`enableCompression(false)`). With it on, Spring sends `Accept-Encoding: gzip, deflate` and
  inflates `deflate` as zlib, but cbr.ru (ddos-guard) answers with raw deflate: every CBR read failed with
  `ZipException: incorrect header check` (verified 2026-11-09). `MockRestServiceServer` replaces the request factory,
  so transport behaviour is tested against a local `HttpServer` (`MarketDataHttpTest`).
- The daily collection cron is `invest.schedule.collection-cron` (default `0 5 19 * * MON-FRI`, zone
  Europe/Moscow); app tests set it to `-`, which disables the schedule. Avoid replacing `app` during that run.
  `DailyCollectionJob.syncOnStartup` refreshes only market data, not a missed portfolio snapshot. A positive
  bar count with zero warnings does not prove that the expected closing date is available.

## Rules

- Responses are untrusted: parse into typed values; never echo raw text to Telegram without `escapeHtml`.
- Every adapter failure is a `MarketDataException`; `MarketDataSync` turns it into a warning, one source failing never
  fails the run.
- Spring 7 `RestClient` error messages embed the response body, so `MarketDataException.message` may carry raw
  source text: log it, never put it in a reply.
- Tests use `MockRestServiceServer` with trimmed recorded responses; nothing in tests calls the live services.
