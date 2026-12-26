# Market data (MOEX ISS, Bank of Russia)

Facts verified against the live services on 2026-11-01. Re-verify before relying on anything not listed here.

## MOEX ISS (`https://iss.moex.com`, no key)

- Candidate board prices use `PREVDATE` and `PREVPRICE`. Use the actual exchange session
  for quote freshness and trade evidence. The time a review fetched a row is separate.

- T-API `classCode` equals the MOEX board: TQBR, TQTF (shares/funds), TQOB, TQCB, TQIR (bonds). Indices: board
  `SNDX`, except MCFTR, MOEXIT, MOEXRE on `RTSI`. MOEXTL is discontinued (history ends 2026-03-19).
- MOEX's 2026-06-22 board consolidation maps RUB fund boards TQTF/TQIF to TQBR, not to SPBRU
  (`https://www.moex.com/n99974`, `https://www.moex.com/media/version-2026-2.pdf`, p. 5). On 2026-12-14
  T-Invest `GetInstrumentBy` matched ISIN, position UID and asset UID, but not FIGI or instrument UID,
  for GOLD, OBLG and TPAY across TQTF/TQBR. A board change is not a sale or a change of unit count.
- `SPBRU` is not a supported MOEX board. `TRUR@` on `SPBRU` and `TRUR` on `TQTF` share ISIN and asset UID,
  but have different position UIDs and FIGIs (verified 2026-12-14). Do not infer a transfer or use the MOEX
  series as the other venue's turnover for policy checks.
- ISS description TYPE=exchange_ppif for GOLD, OBLG and SBMX (2026-12-17).
  Use the exact ISIN and board when matching the broker catalogue.
- For daily candidate checks use fixed ISS `securities` feeds with projected columns. On 2026-12-17
  the TQBR board included shares and funds. The bonds market included both TQOB and TQCB.
  Match BOARDID, SECID and ISIN locally. CURRENCYID=SUR does not imply a RUB bond nominal.
  TQCB included USD and CNY FACEUNIT rows settled in SUR. PREVPRICE belongs to PREVDATE.
- MOEX confirmed a 1:10 split for T (RU000A107UL4), trading resumed on 2026-04-17. The adjusted reference
  close for April 16 was 319.68 RUB; the lot remained one share. Do not equate the trading boundary with an
  exact depository posting time. See `https://www.moex.com/n99355` and `https://www.moex.com/n99222`.
- Use `iss.meta=off` and `iss.only=<blocks>`; a block is `{"columns": [...], "data": [[...]]}`. Read decimals from
  the JSON literal, never through `Double`.
- History: 100 rows per page; follow `history.cursor` (`INDEX`, `TOTAL`, `PAGESIZE`) with `start=`.
- Full market sync scans held series for internal gaps on stored IMOEX sessions within 400 days after
  incremental collection. Share three rotating requests per run between held single dates and calendar
  months for absent series with executed sales or redemptions through the account snapshot. For absent
  series save only missing sessions before the last exit. Start each rotation with the last eligible IMOEX
  session before January 1 for YTD opening marks. Keep trade dates local. A session does not prove a trade.
  Keep missing bars absent and never substitute a different board. Income report reads stay local.
- TQBR history checked 2026-12-19 for SBER on 2026-12-08. Default TRADINGSESSION=3
  gave LOW 277.22 and CLOSE 278.94. With tradingsession=1 the row reported
  TRADINGSESSION=1, LOW 277.44 and CLOSE=LEGALCLOSEPRICE=278.41. Session 2
  had no LEGALCLOSEPRICE. Require explicit session identity for extrema, since
  LEGALCLOSEPRICE alone does not scope HIGH or LOW. Preserve aggregate turnover separately.
  Use from and till for single-security history. A date parameter alone on the SBER endpoint
  returned 100 rows starting 2020-06-22 instead of the requested 2026-12-08.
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
- For dated TQOB/TQCB board history check FACEUNIT separately from CURRENCYID. ISS on
  2026-12-16 returned a CNY issue trading in SUR. Match BONDTYPE, BONDSUBTYPE and
  COUPON_DETAILS together. A linker can have fixed coupons, and a fixed coupon can have an offer.
  On TQCB, ISS /index.json securitytypes distinguishes exchange_bond and corporate_bond
  from municipal_bond and subfederal_bond. Require the exact issue ISIN and non-government
  broker sector for both corporate categories (verified 2026-12-17).
  Compare YIELDCLOSE in percentage points with same-date yearyields.value at DURATION / 365.
  A candidate bond needs the exact expected quote session for both yields. Interpolate
  the stored curve at the current bar duration. Never redate weekly screening values.
- G-curve: `/iss/engines/stock/zcyc.json`, block `yearyields`; several `tradetime`s per day, keep the latest; empty
  on ordinary weekends. In the digest, accept yields dated today or as far back as the previous main session. Keep older yields dated and marked stale in HTML, but exclude them and their evidence dates from
  the model request. Index closes still require `MarketCalendar.expectedCloseDate` for the model.
- A candidate board's previous price establishes listing eligibility. For a BUY
  use a positive-turnover close from the expected main session on the exact board,
  including after 19:00 MSK. Compare same-day prices numerically. Refresh the
  public share shortlist (at most 12) before private filtering, reuse confirmed
  prices by session and cool down unsuccessful reads for an hour. Broker P/E and
  dividend yield retain ShareScreen.asOf, never the listing check timestamp.
  Use the seven-day fundamental window. Match outside issue and curve observations
  to the price date even when a weekend exceeds two calendar days.
- `/iss/securities/{SECID}/dividends.json?iss.meta=off` returned HTTP 200 with only `description` and
  `boards` for SBER, SBERP, X5 and PHOR (2026-12-13). A missing expected block is not a successful empty result.
- `YIELDCLOSE` is an effective annual yield; `DURATION` is Macaulay duration in days. The bot shows modified
  duration (`D`), so it is shorter than MOEX `DURATION`/365 (RU000A10FMY2 on 2026-11-09: 781 days = 2.14 years
  Macaulay, D 1.85).
- MarketCalendar covers main MOEX sessions for 2025-2027. Verify against ISS SNDX/IMOEX TRADEDATE
  (observed through 2026-12-14), https://www.moex.com/n105719, https://www.moex.com/n106462 and
  https://fs.moex.com/f/24030/podrobnyy-kalendar-2027.pdf (domestic RUB column). Additional sessions
  belong to the next trading day. A working Saturday can have its own close. Keep the weekday estimate
  outside coverage for freshness only as an approximation. Update coverage bounds alongside exceptions.
  Do not infer the settlement of a weekend execution or a dividend cutoff from a main close.
- Domestic RUB bond metrics use T+1 from the snapshot trading date via MarketCalendar.rubBondSettlement.
  Skip metrics outside calendar coverage or for other currencies. The archived inputs use the same date.
  For RUB bonds, T-API accrued interest refers to it, and a coupon paid on it goes to the seller. Taking them on the
  trade date put RU000A10FMY2 at 17.61 % against MOEX 16.90 % the day before its coupon (verified 2026-11-09).
- Column lists go into the URI template text, not variables: ISS needs literal commas.

- `/iss/securities/{SECID}.json` description fields used by policy profiles: `EMITTER_ID`, `ISQUALIFIEDINVESTORS`,
  `TYPE`, optional `SECSUBTYPE`; structured bonds are marked by `SECSUBTYPE = Структурные облигации` and/or
  `BOND_TYPE = Структурная облигация`; mortgage bonds use `SECSUBTYPE = Облигации с ипотечным покрытием`.
- The security-info refresh stores the qualified-only flag and description type/subtype. A non-OFZ bond without
  a description or feature override has unknown features (`FEATURES_UNKNOWN` blocks BUY).
- `MarketDataSync.syncInstrument(instrument)` refreshes one candidate's market bars and bond references using the same
  locking, age, and warning behavior as collection of held instruments.

## Corporate events and news

- For issuer dividend checks in /news events require ordinary TQBR shares with exact ticker and ISIN. ISS confirmed X5 RU000A108X38,
  PHOR RU000A0JRKT8 and LKOH RU0009024277 on 2026-12-17. Check active positive RUB per-share amounts for blank or Regular Cash
  types against unique issuer record dates. Keep detection day separate. Skip cancellations and never use
  missing rows as proof. Read each fixed public page once per review, including failures, without parameters.
  Do not include broker, portfolio or calendar fields in requests.

- `https://www.x5.ru/ru/investors/dividends/` serves an HTML table with separate record date, ex-date,
  T+1 last buy date, total and per-share dividends. Do not infer ex-date from record date or treat a board
  recommendation as shareholder approval. X5 robots.txt disallows `/wp-content/uploads/`.
- `https://www.phosagro.ru/investors/dividends/` serves `z-table-row` entries with separate amounts per GDR
  and per share. Validate `:columns` after normalizing NBSP and `<br />`. Column 3 has RUB per ordinary
  share, 5 has record date (zero-based). The separate tax-agent table differs. First row on 2026-12-17
  was H1 2025. Missing recent rows do not rule out later events. The site's
  robots.txt disallows query strings and PDFs, among other paths.
- `https://lukoil.ru/InvestorAndShareholderCenter/Securities/Dividends` has several tables.
  Match the record date and RUB per share, excluding total rows. The www host redirects.
- For /news events financial statements use the fixed X5 financial-statements index and PHOR
  reports_and_results index. Do not fetch PDFs. Bind X5 desktop rows to the adjacent IFRS or RAS
  heading and the issuer name. PHOR uses Vue v-slot:body and v-slot:content, with fin-quarter or
  financial-quarter IDs. Permit both slots only on the statement index. Require agreement with the title.
  Report only listings with the exact nonfuture calendar date, year and period end month.
  Show cumulative months separately from the broker period. A Q3 event and nine-month document
  can share an end date. That does not identify the broker's standard or establish earnings figures.
  Read each issuer index at most once per review, including failures.
- FinancialMonitor uses only the six fixed public issuer adapters. Keep one successful observation per
  issuer and Moscow Monday-based week. A failed, incomplete or regressed period cannot overwrite it.
  Use only Yandex quarterly group results. Keep capex and Yandex debt out of automatic comparisons.
  The first observation supplies context only. For a newer period compare against its published prior
  year. For same-period revisions compare against the preceding saved observation. Do not compare
  successive quarters or re-emit unchanged results as events. The screening defaults are inclusive
  at 20% of absolute nonzero base, 2 percentage points of margin or 0.5x leverage. Also flag sign
  changes involving profit or net margin, including zero. These are descriptive filters only.
- Candidate issuer reports require exact TQBR ticker and ISIN. The public TQBR table on
  2026-12-17 confirmed MGNT RU000A0JKQU8, PHOR RU000A0JRKT8, YDEX RU000A107T19,
  PLZL RU000A0JNAA8, GMKN RU0007288411 and HYDR RU000A0JPKH7. Use the existing weekly
  observation locally. Broker TTM has no confirmed period end for comparison with these reports.
- For private /news financials, derive risks and improvements only from verified like-for-like
  periods in the displayed report. Keep Yandex quarter and cumulative results independent.
  Compare net debt separately from leverage. Lower debt, leverage and TCC are improvements.
  Treat higher revenue, earnings, margins and production as improvements. A shrinking net loss
  or a recovering but still negative net margin retains a risk alongside the improvement.
  Keep capex descriptive. Never infer a score, cause or trade from these directions.
- PHOR's `https://www.phosagro.ru/investors/reports/year/` lists interactive reports as
  `https://arYYYY.phosagro.ru/` with matching «ИНТЕРАКТИВНАЯ ВЕРСИЯ YYYY» labels.
  Annual links are in the Vue v-slot:body template. Preserve that slot on this index.
  Construct the performance URL only from the verified completed year. The 2025 annual report uses the literal path `https://ar2025.phosagro.ru/perfomance-review/financial-performance/`.
  In «Основные финансовые показатели» the visible sticky header identifies 2023, 2024 and 2025.
  The duplicate content thead is aria-hidden. A second header dates debt balances at each December 31.
  Match exact unadjusted rows in millions of RUB and the 12-month net debt / EBITDA multiple.
  The last column is a percentage change. Keep historical annual figures separate from quarterly events.
- Polyus `https://www.polyus.com/ru/investors/` embeds annual chart JSON in data-chart on
  text-four-charts__chart cards. Use the same three consecutive completed years for USD millions,
  thousand ounces of gold produced and TCC in USD/oz. The dashboard also has empty canvas placeholders.
  Never equate production with sales or TCC with AISC.
- The Nornickel 2025 financial overview at `https://ar2025.nornickel.ru/business-overview/financial-overview/`
  needs the trailing slash. Its key metrics figure uses millions of USD, 2024 then 2025, followed by
  change. Exclude tooltip notes from metric names. Check net debt / 12M EBITDA to one decimal.
- The RusHydro 2025 report at `https://ar2025.rushydro.ru/results/economics-and-finance.html`
  lists 2023–2025 EBITDA and net profit/loss in RUB billions with separate percentage margins in
  «Показатели прибыли». The last column is relative change, including a loss-to-profit reversal.
  Keep adjusted profit attributable to shareholders separate from the group result.
- Magnit publishes annual 2021–2025 data at `https://www.magnit.com/ru/shareholders-and-investors/key-figures/`.
  Use consecutive completed years from the z-table after «Финансовые показатели», verify :columns and each zero-based cell index.
  Revenue and capex are rounded billions of RUB. EBITDA and net income are margins in percent.
  Do not infer absolute profits or debt from rounded margins or the leverage multiple.
- Yandex IR lists the current release year at `https://ir.yandex.ru/financial-releases`.
  Use `?year=YYYY` for a specific year. Check article data-url against the title link, quarter
  and Russian publication date. Q4 is published the following year. Never follow arbitrary hrefs.
  Q4 2025 has a standalone seven-row group summary with three- and twelve-month columns.
  The segment summary omits unadjusted profit. Rounded debt components differ from the published
  total by 0.1 billion RUB. The release explicitly notes rounding of totals.
- Yandex IR publishes HTML at `https://ir.yandex.ru/financial-releases?year=2026&report=q3`
  and the corresponding q1 and q2 links. Q1 repeats revenue and net income in two tables.
  Use the standalone summary with units and an explicit change column.
  In 2025 standalone summaries, Q1 and Q2 also contain a separate EBITDA excluding operating
  lease expenses. Never substitute it for adjusted EBITDA. Q1 uses a shorter lease definition.
  Q2 and Q3 of 2026 place the group block above segments in a single table. Validate period headers and
  year order before reading quarterly and cumulative billions of RUB. Keep adjusted EBITDA and
  adjusted net debt distinct from unadjusted profit. The published leverage denominator spans four
  quarters. Reconcile debt plus the specified leases less cash and deposits at the same quarter end.
- `https://www.cbr.ru/development/RSS/` lists public RSS XML: `/rss/RssNews` (site updates), `/rss/RssPress`
  (press releases) and `/rss/eventrss` (events and commentary). Items sampled had `guid`, `link` and `pubDate`.
  Distinguish publication time from event date. Cite the original page; see `https://www.cbr.ru/about/`
  for attribution, non-commercial use and specific notification requirements for structured link collections.
- `https://www.e-disclosure.ru/` and its robots.txt returned HTTP 403. Never bypass restrictions or treat a
  failed fetch as evidence that no event occurred. Public access alone does not establish reuse rights.

## Bank of Russia rating repository

- The isolated browser returns HTTP 503 with an allowlisted failure code. Do not propagate arbitrary response
  text or turn incomplete pagination, a challenge, or failed transport into an empty registry observation.
  The public form can return HTTP 200 with status error and a generic error array. Treat that
  as REGISTRY_ERROR, with challenge detection taking precedence. The form can display «0 материалов найдено»
  on an application error. Only a complete successful response establishes an empty result.
  Persist only allowlisted RatingStage values. A null stage on old failures means the reason is unknown.

- Share the persisted once-per-ISIN Moscow-day limit across startup, scheduled batches, weekly bond
  selection and `/check`. A failure with a null stage still counts. Take up to 10 pending holdings per batch,
  never checked first, then oldest attempt. Recheck the day and latest attempt under the shared lock.
  Status reads never contact a source or spend an agency reservation. Rebuild coverage from the latest
  checks for current held issues, even when the daily queue is empty. Stage counts can include older
  checks. Count today's attempts and completed registry searches separately. A non-null observations
  array means a completed search, even if empty or missing agency confirmation. Show the earliest retry
  date only for today's failed registry searches. Keep the last successful search across all retained
  checks separate from current agency proof and its age.

- In archived facts, an instrument-bound candidate curve has duration in days. Common market
  tenors are in years. A RUB_PER_UNIT candidate CLOSE_TO is rubles per security, including
  accrued interest for a bond. An FX quote uses the foreign currency as its denominator.

- NKR initial assignments can cover an issuer and issue together or one exchange-traded issue alone.
  For the latter, require one date, one two-cell ISIN row and one opening paragraph matching the
  headline on issuer, series and grade. Match its ISIN against the table and the sole senior unsecured
  issue description. Require the exact sentence about no impact on the issuer either at the end of
  that description or in the next paragraph. The explicit issue grade must immediately follow that
  sentence. Match ISIN, date and grade to the registry record. An issuer grade alone cannot confirm
  an issue. Preserve unconfirmed registry rows on an agency mismatch.

- Separate opt-in `docker-compose.ratings.yml`; use no credentials, shared app volumes or published ports for the
  browser. Under Colima the default container profile failed with `No usable sandbox`; sandboxed Chromium launched
  as `pwuser` with Playwright v1.58.2's `utils/docker/seccomp_profile.json` (SHA-256
  `cc3e61cabda6bbc1e53e54d27ba4d55a9d3be829b6dd1a596f4a7b31b1cc7849`). Keep browser sandbox and TLS verification on.
  Chromium headless shell can reject chrome://sandbox with ERR_INVALID_URL. On the ratings VM
  verify the active renderer after opening a local page. Its process must omit --no-sandbox,
  have NoNewPrivs=1 and Seccomp=2 and install additional filters beyond the Node process.
  Chromium may rewrite its argument list as a single space-separated process title.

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
  G-curve dates from stored main-session IMOEX/SNDX sessions within the 400-day lookback, never before the first
  stored curve. The in-memory cursor rotates past unavailable publications; a restart resets only the order.
  This detects absent dates, not missing tenors within a published date. FX has no historical repair pass.
- Compression is off (`enableCompression(false)`). With it on, Spring sends `Accept-Encoding: gzip, deflate` and
  inflates `deflate` as zlib, but cbr.ru (ddos-guard) answers with raw deflate: every CBR read failed with
  `ZipException: incorrect header check` (verified 2026-11-09). `MockRestServiceServer` replaces the request factory,
  so transport behaviour is tested against a local `HttpServer` (`MarketDataHttpTest`).
- The daily collection cron is `invest.schedule.collection-cron` (default `0 5 19 * * MON-FRI`, zone
  Europe/Moscow); app tests set it to `-`, which disables the schedule. Avoid replacing `app` during that run.
  `DailyCollectionJob.syncOnStartup` refreshes only market data, not a missed portfolio snapshot.
  Compare persisted dates through `MarketSeries.closeObservation` after sync and in status.
  A positive bar count alone does not establish coverage. Future and non-session bars are stale.
  Use the shared `MarketDataSync.INDICES` catalogue including RGBITR/SNDX and MCFTR/RTSI.

## Rules

- Responses are untrusted: parse into typed values; never echo raw text to Telegram without `escapeHtml`.
- Every adapter failure is a `MarketDataException`; `MarketDataSync` turns it into a warning, one source failing never
  fails the run.
- Spring 7 `RestClient` error messages embed the response body, so `MarketDataException.message` may carry raw
  source text: log it, never put it in a reply.
- Tests use `MockRestServiceServer` with trimmed recorded responses; nothing in tests calls the live services.

## Price moves in /news

- Use the expected MOEX main-session close date and consecutive same-board closes in the correct unit.
  Require two for bonds and 21 for shares and ETFs. Keep missing series out of checked counts.
  InstrumentStats.volatility20 is annualized. Divide by √252 before applying the strict daily 2σ threshold.
  Reuse verified split history. Unknown split evidence disables equity comparisons.
- Rank same-Moscow-date headline matches only by unambiguous UID. A headline may follow the close.
  Publication time alone establishes neither event time nor cause.

## On-demand /news events

- ROTATION fills unused event slots for positive non-currency holdings identifiable by
  an unambiguous ticker or ISIN. Deduplicate by UID across accounts. Skip UIDs with a
  stronger trigger. Check unseen holdings first, then the oldest checks after ten MOEX
  sessions in (last, today]. Use the existing three-Moscow-date headline window.
  Keep /news and previews read-only. Save displayed UIDs alongside official rendered
  parts only when both feeds are complete. Read through SENT runs only so recovery
  activates the same history on final confirmation. A scan does not verify an article.
- Use fresh MOEX bond schedules (under seven days, never future) for held bonds. Check for
  offers and positive amortization or maturity through Moscow today + 14 inclusive. Ordinary coupon
  dates do not prove resets. For eligible shares use EventHistory only when the calendar is enabled.
  Include active reports from the previous through the third next trading day and fresh unambiguous
  dividend additions, changes or confirmed cancellations detected in the last three Moscow dates.
- Compare consecutive expected SNDX closes in points for IMOEX (>2%) and RGBI (>1%) in absolute terms.
  For official USD/RUB (>2%) require today's effective rate against yesterday or Saturday to Tuesday.
  For key rate changes use adjacent dates or Friday to Monday, with the change in the last three
  Moscow dates. Skip missing pairs. Match macro titles by topic and date without a security code.
- Use IssueRatingHistory.recent (four checks per ISIN, including failures) for held or watched bonds.
  Require a check today or yesterday and a release in the last three Moscow dates. Compare one agency
  and TBND issue on a compatible scale. A withdrawal needs a previous grade. UP and DG must agree with
  CreditRating ordering. Never bridge a failed or ambiguous check. Keep registry events informational.
  Ignore titles preceding the release. The reader does not trigger a refresh or spend agency queries.
- For TTM events use the current Moscow week's stored FundamentalsMonitor comparison once.
  Group changed metrics by listing UID. Use the broker check date, never infer a release date.
  Match only unambiguous listing codes and changed metric terms in the last three Moscow dates.
  Do not refresh, send broker figures to a model or reserve extra article slots.
- Rank by Topic weight, doubled for portfolio and market events relative to watches. Prefer distinct
  instruments or macro topics before filling extra slots. Reuse PriceScan for moves.
  In /news use HeadlinePlan for both publishers. Rank event matches before broad market
  mentions within each display group. Promote one headline per macro theme from the current
  and previous two Moscow dates, excluding future items. A theme is a title match only.
  EventQueryPlan fixes the five displayed events and up to two distinct ISS articles before
  either review callback runs. Use only offered titles and share lazy results including failures.
  For each event, check an eligible issuer page or market pair before the matching article.
  Only the top two displayed events can schedule both. For other events prefer the direct
  source when available. Skip ineligible checks (e.g. cancelled dividends, future reports).
  Keep skipped matches distinct from absent headlines. In event reviews execute in ranked
  order even though article excerpts appear at the end. Never reassign slots after failures.
  Manual numbered article requests are independent.
  Require an unambiguous code and matching session date for moves,
  or a matching topic and publication within the last three Moscow dates for scheduled events.
  Reject future headlines. Skip both feeds without triggers. Otherwise /news events reads one MOEX page
  and one CBR event RSS feed. Apply identical local matching rules to each publisher separately.
  Show up to five events, two distinct MOEX article checks including failures and three distinct
  CBR links. Never pass CBR IDs to MOEX article or mirror lookups. No model or broker.
- Allow two additional direct macro lookups in display order, failures included. Compare both exact
  saved values and dates, independent of title matches. The event button defers reads until first use.
  ISS history on SNDX returns SECID,BOARDID,TRADEDATE,CLOSE for both IMOEX and RGBI in one bounded GET.
  CBR XML_dynamic.asp uses literal dd/MM/yyyy dates and R01235 for USD. Verify ValCurs ID and range,
  both Record Ids, nominal 1 and matching Value and VunitRate. A Saturday to Tuesday window can yield
  exactly two records. Use adjacent effective dates from /hd_base/KeyRate/ for the key rate.
  Never infer the effective date from a press release or treat a matching percentage as a pair match.

## Private digest research

- DIGEST_RESEARCH_ENABLED is independent of automatic scheduling and OmniRoute. Keep the
  default off. Use the admitted DigestInput analyses and capturedAt for new private runs.
  Scan both feeds once even without triggers for up to two distinct market themes and three
  portfolio titles from the capture date or two preceding Moscow dates. Match unambiguous
  exact codes of positive non-currency holdings. Exclude event links by publisher and ID,
  reject future titles and distinguish missing coverage from no matches. Keep refresh
  commands in the manual flow. Use
  the event priorities and direct checks above. Share one ResearchBudget with zero
  extractions. After event and stored market checks, use one remaining query for the
  Interfax index, at most one article published by capturedAt and one optional
  primary lookup. Reuse an attempted IMOEX pair (including failures) across both checks.
  No provider search. Keep this comparison out of verified and withheld fact sets.
  Never refresh holdings, watch entries, ratings or weekly observations.
- Run private research before modelRequest. Ordinary previews may reuse the last in-memory
  preview research on the same Moscow date with equal sheet (apart from capture time),
  instrument UID mapping and policy. Show the original check time. Test previews must
  neither read nor fill this cache. Official runs start a new scan and clear cached previews. Keep public text,
  URLs and check outcomes in rendered parts, outside FactSheet. Reuse persisted parts
  on retry or recovery. Test enabled wiring with primary NewsSource,
  CbrEvents and ResearchPages fakes. A fake MoexPort or CbrPort alone does not replace them.

- Review market evidence and news availability are separate. Report the MOEX and CBR pages
  from the existing scan. A recent feed needs a usable title dated today or on either of the
  previous two Moscow dates. Reject future items. Never use a feed state as evidence for a claim.
- DigestMarketChecks uses the same budget as event research. Compare stored CBR rates
  from the last three Moscow dates by effective date, unit and exact decimal value.
  Finmarket republishes CBR. It can expose a conflict but cannot confirm a rate alone.
  Reuse same-day CBR and MOEX event observations, including failed attempts. Compare
  the current close independently of the change across a pair. Do not retry the same
  key-rate table within the run. Only tag eligible facts per secrets.md.

## Public evidence in /news

- Share one ResearchBudget across both feeds and deferred event, movement and macro
  reviews of a single /news report. A lookup can use one search, up to three page reads
  and one model extraction. Charge before I/O, including failed attempts. Count the two
  feeds as one lookup, each ISS article and mirror as one, each direct issuer or market
  check as one, and the key rate and FX tables as two separate lookups. Keep the two-article
  limit. A new explicit command has its own budget. CandidateInsights uses a separate run
  with a general feed and up to two candidate article lookups. Broker data is outside it.
- /news macro reads KEY_TABLE, KEY_DECISION, both RateSource tables and the two calendar pages. Keep
  decision and effective dates separate. Verify the parsed decision sentence locally.
  Never call KeyRateSearch from macro. Only /news keyrate and its explicit AI button may
  pass a search adapter for the key rate. Cache the macro button result with the originating news report.
- WeeklyCalendar uses fixed public Telegram previews for Rosstat (rosstat_official,
  query ИПЦ) and Minfin (minfin, query ОФЗ). Charge one query and page per channel,
  after higher-priority checks. No Bot API credentials, portfolio input or model calls.
  Validate channel, owner, unique post ID, exact permalink and timestamp. Ignore forwarded
  messages. Never follow embedded links. Use the digest cutoff even for later fetches.
  The Moscow weekly schedule is indicative. Fixed public holidays do not determine
  a replacement release date. MOEX main sessions only inform the auction warning.
  Apply dated moves to individual nominal slots, preserving neighboring order.
  Rosstat post 4066 appeared on Saturday November 7 for October 27 to November 2.
  Label the post date separately from that interval. Require an explicit weekly CPI index and
  seven-day period, never substitute monthly data or interpret the index as a change.
  Accept an omitted year only when the end falls one to five Moscow dates before
  publication and both endpoints match the same seven-day interval across rollovers.
  Check both dates in the OFZ cancellation headline against the body. Missing evidence
  cannot establish an auction. Do not treat other t.me channels as primary sources.
  A matching Minfin cancellation takes precedence over MOEX. Check announcements
  only on the Moscow date of the slot or the preceding day. Direct /news macro can
  spend one remaining query on the ISS list and detail. The button and digest
  reuse the original list, including failures, and respect both event article slots.
  Reject a partial list, conflicting notices or a publication past the admission cutoff.
  MOEX ISS 104876 and 105076 both use аукциона and compact № codes for one
  and two issues respectively. 106566 and 106814 use аукционов for two. Require
  one PACT table per distinct issue. Match issuer, trading code, RMFS number and
  either Дата начала размещения or Дата проведения аукциона. Table order can
  differ from title order. Match период сбора заявок by issue within that table,
  separately from период удовлетворения заявок. Never infer execution from a notice.
  Store normalized public facts only in macro_calendar_event, separately from
  holding rotation. Use publisher ID, subject date, kind and validated value to
  deduplicate. A single cancellation can cover two days. The history command
  reads up to 12 items by publication date without refreshing any source.
  Direct macro, its lazy review and official rendering can archive observations.
  Do not persist preview observations or use history as live confirmation.
  OfzResults reads the same Minfin page. Use the newest unique result headline
  within 14 days. Label publication date separately from the next scheduled slot.
  Cross-check issue IDs against the footer even in reverse order. Compare sold face
  amounts with the headline after converting additional placements from millions
  and rounding only approximate totals. Never substitute proceeds or offer sizes.
  Keep extra placement identity absent unless explicitly named. A failed indexed
  auction needs its own matching date. Never derive yield for a floating issue.
- /news web uses one Interfax business index and up to two article pages. /news web search
  may add one metered, fixed public search to the same query. Never fetch returned URLs.
  Rebuild only canonical HTTPS business paths from positive decimal IDs. Match listing
  headline and Moscow timestamp when present. Require the article canonical URL, dated
  heading and a visible lead quote. One publisher is REPORTED only. Keep publication
  time separate from event dates. When the first quote reports a single rate decision,
  spend the last page slot on KEY_DECISION instead of another article. Compare the exact
  resulting percent and action only when the official decision date matches the Moscow
  publication day. Never endorse the rest of the article or use the effective-date table
  as a decision. No command here needs holdings or a model call.
- /news web index reserves the third page for SNDX/IMOEX. In default mode the CBR
  decision has priority. Check only a unique main-session statement at the start of
  either of the first two visible paragraphs. Require the Moscow weekday and a trading
  date at or after 19:00 MSK. Compare the close exactly and compute the signed change
  from consecutive closes, rounding once to the precision printed by Interfax.
  A matching rounded percentage cannot confirm an exact closing value.
- /news web fx uses the Interfax index, one currency article and the CBR daily table.
  Require one complete official fixing paragraph in the first two visible paragraphs,
  a matching currency name and single-unit suffix, and an effective date on the Moscow
  publication day or the next day. Compare exact rubles per unit only against verified
  rows for that date. Exclude market quotes and changes in kopecks. Reuse any CBR
  table attempt within the same digest, including failures. Do not promote the article
  or change the verification status of stored facts.

- Keep research on fixed HTTPS endpoints without redirects or portfolio parameters. Bound each HTML body
  to 2 MB plus one overflow byte and use a 10 s read timeout. PublicResearchPages uses JDK default trust
  for CBR and Finmarket. Use moexHttpClient() for www.moex.com as well as ISS. Default Java trust
  failed the public article handshake on 2026-12-16. The dedicated client returned 200.
- MOEX /n<ID> has h1.news_title, .news_date (Moscow minute precision), and .news_text. Compare only
  after validating the offered ID through ISS and matching the web title and minute. ISS and the public
  page share one publisher. Suppress event summaries on conflicting excerpts.
- CBR /press/keypr/ carries the dated board decision in the lead paragraph. Only that
  sentence may reach KeyRateSearch. The optional second line of keyDecision() is a local
  meeting notice from the same main#content .landing-text block. Require one notice,
  a strict date after the decision and explicit Moscow publication time. Do not confuse
  the earlier discussion summary date with the next meeting. An elapsed publication
  time does not establish a new decision. In private digests reuse any Interfax decision
  lookup, including failure, or spend at most one remaining query and page after news.
  Evaluate the meeting status at capturedAt. Keep it out of model input and fact checks.
- The independent page
  /hd_base/KeyRate/ lists daily rates in descending order. These dates have different semantics.
  Fetch the canonical table URL even when search misses it. If extracted decision rate differs from the table, label a conflict. Reject implausible extracted rates before rendering. Never request the URL supplied by a model.
- CBR /currency_base/daily/ (UTF-8) gives the effective date in the h2 immediately before .table-wrapper.
  Finmarket /currency/rates/ (Windows-1251) has a dated table.karramba caption and a separate change column.
  Verify headers, nominal 1 and one row per currency. The publisher republishes the CBR fixing.
  Compare identical currency, date and unit only, never the displayed change or a live market price.
- ClaimVerifier matches normalized quotes to the exact fetched URL. Keep source identities grouped by
  publisher domain. Give each numeric metric key its subject and period. Exclude unverified evidence
  from corroboration and conflict checks. Use event date before publication date, never retrieval time.
  Keep unclassified percentages and undated FX values out of comparison groups. For MOEX use the
  main-session reference-price template, exact security code and effective date. ISS and the mirror
  already provide decoded text. Never parse those excerpts as HTML a second time.
  Movement reviews reuse the offered MOEX list. Match exact unambiguous codes on the scan date,
  at most two distinct articles per report. Resolve callbacks without I/O and reuse the result.

## MOEX publications

- Public ISS `/iss/sitenews.json?iss.meta=off` returns the `sitenews` table with `id`, `title`,
  `published_at` and a separate cursor. The first page observed in December 2026 contained 50 rows.
  Match identifiers locally. A headline proves publication only, not an event date or price causality.
  Build links from positive numeric IDs at `https://www.moex.com/n<ID>`. Never render raw HTML bodies.
- The automated candidate feed caches the first nonempty ISS news page per Moscow trading
  day. Apply 10 s and 2 MB caps. Use the same token matcher as /news on the last three
  Moscow dates. Only unambiguous exact tickers of at least three characters and valid ISINs
  can enter CandidateFacts as publication IDs. Keep issuer name matches tentative, display
  only, and separate from any valuation, trading decision or exclusion. Never pass titles to a model.
- ISS 107250 and 107244 put the security code beyond the first 300 characters in corridor
  notices. For candidate research skip only the exact NCC methodology preamble before taking
  a verbatim excerpt on both endpoints. Keep the date, Moscow minute, side and security in
  the comparison key. The REPO Y0/Y1Dt boundary percentage and the equivalent risk rate
  are different measures. Select at most two public articles before matching private candidates.
- For a selected headline, ISS `/iss/sitenews/{id}.json?iss.meta=off` returns the `content` table.
  Check a single row against the offered ID, title and Moscow timestamp before quoting. Read at most
  2 MB plus one overflow byte. Parse HTML locally with jsoup, never follow embedded links. A publication
  in the last three Moscow calendar dates does not establish a recent event.
- MOEX ISS news 107105 and 107104 use a trading-day restriction prefix, 107103 a Russian long-date
  index launch, 107100 a numeric NCC effective date. Match explicit wording in the verified excerpt,
  not arbitrary dates in headlines or tables. Use Unicode word boundaries for Cyrillic on the JVM
  (`(?U)` for Java regex). Keep the event date separate from the publication timestamp.
- MOEX ISS 107105 and 107104 explicitly specify +10% of the reference price in the first list item.
  For a main-session restriction show the positive signed limit only with that explicit basis and
  a single percentage in the excerpt. ISS 107098 names a listing decision date and a separate
  trading start date in clause 1. Require both roles and chronological order. Never extend this
  match to every instrument in the article or infer actual trading from a scheduled date.
- CBR `/rss/eventrss` returned 100 items on 2026-12-16. Accept only numeric event IDs from exact
  `https://www.cbr.ru/press/event/?id=<id>` links. Keep CBR events separate from MOEX button IDs.
  For issuer mentions, read stored SecurityInfo.emitterId via MarketDataSync.seriesOf semantics.
  T-Invest's InstrumentMapping leaves Instrument.emitterId null. Name hits are candidates only.
- On 2026-12-17 MOEXBMI index analytics for 2026-12-16 returned 100 rows in pages of 20.
  Pin date and start on every page of /iss/statistics/engines/stock/markets/index/analytics/MOEXBMI.json,
  verify analytics.cursor and reject mixed dates, duplicates or incomplete pages. TQBR daily candles
  include calendar weekends. Use main-session history for policy turnover and drawdown.
