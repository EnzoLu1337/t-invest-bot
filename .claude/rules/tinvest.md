---
paths:
  - "broker-tinvest/**"
---

# T-Invest gRPC adapter

- Use the contract jar `ru.tinkoff.piapi:java-sdk-grpc-contract` with grpc-java from the Boot BOM. Do not add
  `java-sdk-core`: it bundles Sentry reporting to an external host and Jackson 3.0.x.
- Auth is metadata: `authorization: Bearer <token>` and `x-app-name`. Production target `invest-public-api.tbank.ru:443`.
- TLS trusts JDK anchors plus the bundled Russian Trusted Root CA (`tinvest/russian-trusted-root-ca.pem`,
  sha256 `D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31`).
- `BrokerPort` is read-only: no order, sandbox-pay-in or any write RPC in stage 1.
- Live lot check (2026-12-14): `GetInstrumentBy` and `ShareBy` by UID both returned `lot=1` for SBER on TQBR
  (ISIN RU0009029540), matching `securities.LOTSIZE` on MOEX ISS for that board. Use the instrument's lot size,
  not a hard-coded multiplier; this observation does not establish historical lot sizes or those of other boards.
- `InstrumentsService` contract 1.51 (inspected 2026-12-13, not a live access check): `GetDividends` accepts
  UID, FIGI or `ticker_classCode` and filters by UTC `record_date`, not `payment_date`. Include past record
  dates when looking for pending payments. Keep declaration, last buy, record and payment dates distinct.
  `Dividend` has no event ID or explicit ex-date. `dividend_type` is open-ended (including `Cancelled` and
  `Return of Capital`). `dividend_net` is per security, not proof of an owner's after-tax receipt. Use executed
  operations for credited cash; never infer it from the issuer payment date.
- Contract 1.51 `ShareBy` returns `Share.share_type` (verified in the cached contract and in-process mapping).
  Retain explicit subtypes, including ADR and GDR; omitted/unspecified and unrecognized values map to null.
  The corporate calendar accepts only `SHARE_TYPE_COMMON` and `SHARE_TYPE_PREFERRED` on TQBR in RUB.
  Never infer the subtype from the board or ticker. Existing rows acquire it through normal catalogue renewal.
- `GetAssetReportsResponse.GetAssetReportsEvent` carries publication date and reporting period, not results.
  `NewsRequest` has only cursor and limit. Match `NewsItem.instrument_id` locally by instrument UID. There is
  a source string but no dedicated article URL field; a news item alone does not verify a primary publication.
- T-Bank documents API data as free (`https://developer.tbank.ru/invest/intro/intro`) but restricts access
  to investment clients without retransmission rights (`https://developer.tbank.ru/invest/intro/faq`,
  checked 2026-12-13). Do not forward broker news content to other providers. The published InstrumentsService
  budget is shared across methods (see `/invest/intro/intro/limits`); do not assume a separate quota per UID.
- Live read-only check (2026-12-13): `GetDividends` and `GetAssetReports` accepted `ticker_TQBR` for X5,
  PHOR and SBER. All four sampled dividends had empty `dividend_type`. `payment_date` can be in the future;
  `declared_date` can follow `last_buy_date`. Neither establishes approval. PHOR had last buy 2026-12-10
  and record date Sunday 2026-12-13. Never equate record date with ex-date. Check protobuf timestamp presence.
  SBER had two distinct future dates for Q4 2026, X5 and PHOR had none. Do not deduplicate on period alone,
  infer the accounting standard, or interpret a missing future row as no upcoming report.
- Live UID check (2026-12-14): `ShareBy` by ticker and `TQBR` resolved X5, PHOR and SBER to distinct
  `SHARE_TYPE_COMMON` RUB instruments. The packaged `TinvestCorporateEvents` accepted their UIDs with
  production windows and UTC guard days. Both SBER Q4 2026 report rows echoed the exact UID and arrived
  in reverse date order. X5 and PHOR returned valid empty report lists; their dividend rows retained blank
  types and the same record dates and per-share amounts as the ticker-based check. No ticker fallback needed.
- On 2026-12-14 under Colima, `Thread.sleep(Duration)` returned about 110 ms before the target measured
  by `Clock.systemUTC()` during corporate collection. `CorporateEventsSync` rechecks the clock and waits
  out the remainder, with at most five waits per start to handle a stalled clock. Keep the one-second
  spacing and never repeat a completed RPC to handle an early wakeup. Compare expected UID/kind windows
  with completed checks: successful checks alone do not prove a complete pass.
- Live read-only `News` check (2026-12-13, weekend): `limit=500` returned 366 distinct IDs spanning less
  than 24 hours, `has_next=false`, not strictly ordered by `ts`. Only two items had instrument UIDs; 260
  had content and none had a summary. Do not rely on complete tagging, timestamp ordering, or a historical
  backfill. This sample does not establish a fixed retention period or trading-day coverage.
- A stored snapshot alone does not prove that operations were fetched. `TinvestBroker.portfolio` timestamps the
  response after the RPC, later than collection start. `BrokerPort.operations` excludes `to` and the adapter
  filters out `ts == to`; request through at least `takenAt + 1 ns` to cover the snapshot endpoint. Persist
  `operationsSynced` only after successful replacement; false on old rows and failed refreshes. Digest flow and
  trade checks use the right endpoint's coverage and the interval `(previous.takenAt, current.takenAt]`.
  Changesets `019` (total/cash presence) and `022` (operations sync) default existing rows to false. A
  reconciled cash balance is corroboration, not proof of a successful historical fetch. Do not backfill those
  flags from arithmetic alone. Only one snapshot survives per account and Moscow date; for an earlier intraday
  digest use its archived `factSheet` and account `takenAt`, not the latest same-day snapshot.
- `OperationItem.id` may change over time: operations sync replaces a time window, never merges by id alone.
  `PortfolioSync` starts at the latest stored operation timestamp minus seven days, not seven days before
  the snapshot. Normal sync does not enrich older rows outside that window.
- Contract 1.51 exposes `position_uid`, `asset_uid`, FIGI, ticker, class code and instrument kind on both
  `OperationItem` and `Instrument`. Changeset `026` adds optional position UID, asset UID, FIGI and raw
  broker kind to operations (open text like `raw_type`, including `UNRECOGNIZED:<number>`); legacy rows
  remain null. Never assume historical responses populated them. The contract has no dedicated equity split
  RPC in `InstrumentsService`; matching identifiers alone cannot date a split.
- `GetInstrumentBy` can identify historical futures and options even when `toDomainType()` returns null.
  Distinguish unsupported `INSTRUMENT_TYPE_FUTURES`/`INSTRUMENT_TYPE_OPTION` from `NOT_FOUND`. Contract 1.51
  defines `OPERATION_TYPE_SERVICE_FEE`, `OPERATION_TYPE_MARGIN_FEE`, `OPERATION_TYPE_ACCRUING_VARMARGIN` and
  `OPERATION_TYPE_WRITING_OFF_VARMARGIN` as cash charges or credits, not unidentified share trades. Do not
  generalize this to arbitrary `OTHER` rows. Use the signed payment for variation margin.
  Contract 1.51 defines `OPERATION_TYPE_DELIVERY_BUY/SELL` for futures and
  `OPERATION_TYPE_OPTION_EXPIRATION` separately. The stored operation does not prove a
  complete option premium, settlement and delivery match. Keep unmatched expiry explicit.
- Contract 1.51 `OperationItem.quantity_done` is filled quantity, `quantity_rest` unfilled. On executed trades
  use positive filled units when available; reject contradictory breakdowns. Use positive `quantity` only
  when both breakdown fields are zero. Equal net balances can hide two offsetting partial fills.
- Contract 1.51 distinguishes `OPERATION_TYPE_DIVIDEND` (payment) from `OPERATION_TYPE_DIVIDEND_TRANSFER`
  (transfer of dividend income, mapped to `OTHER`). Do not count the latter as a second payout. Neither
  `Dividend` nor `OperationItem` provides a shared corporate event ID. A payment match is inferred, not a
  broker-confirmed link to a specific record date. `CorporateUniverse.loadLedger` starts at the earliest
  of the year start, window start and first retained snapshot, not necessarily account opening. Do not
  treat that slice as a zero-based trade history. `BrokerAccount.openedAt` is not stored on `Account`.
- A stored dividend refresh can change `close` and `createdAt` without changing payout terms (verified on
  2026-12-15). Preserve the source fields for price comparison and history.
- Positions with `instrument_type == "currency"` are cash, not holdings.
- `TinvestBroker` uses a 30 s deadline and retries UNAVAILABLE, DEADLINE_EXCEEDED and RESOURCE_EXHAUSTED with
  backoff. `TinvestTradingCalendar` makes one separate `TradingSchedules` RPC with a 5 s deadline.
- Live `TradingSchedules` check (2026-12-09): the `from` validation uses a UTC calendar boundary. For the current
  Moscow date, `02:59:59` MSK was rejected with `INVALID_ARGUMENT` (`30003`); `03:00:00` MSK (00:00 UTC)
  and `15:00` MSK returned the matching MOEX day with the same session times. Use UTC midnight for `from` on the
  requested date, not Moscow midnight. Match response rows to the requested Moscow date: even a one-day request
  can return two rows. A date three weeks ahead returned `30002` despite the one-day range; do not rely on distant
  dates for holiday checks. For the verified weekday, `end_time` was 18:54:59 MSK and `closing_auction_end_time`
  was 18:59:30 MSK; the sampled Saturday and Sunday had explicit `is_trading_day=false` and no session times.
- Tests use the in-process gRPC server (`grpc-inprocess`) with fake services; never call the real API in tests.
- Portfolio bond `current_price` is money per bond (RUB), not percent of nominal (checked on real data 2026-10-31).
- `OperationItem.payment` is signed (buys, fees, taxes, outputs negative). Canceled buys carry a positive payment:
  anything that sums operations uses `EXECUTED` only. `OPERATION_TYPE_TAX_CORRECTION` can be positive;
  distinguish gross withholding from net tax. A separate `OPERATION_TYPE_DIVIDEND_TAX` can share the
  dividend's account, instrument and Moscow day without a parent operation ID (observed 2026-12-15).
  This supports a signed subtotal, not a confirmed one-to-one link. Do not subtract an estimated tax again.
- `OPERATION_TYPE_INP_MULTI` / `OUT_MULTI` are cash moved into / out of the account from another account (contract
  javadoc: «Пополнение / Вывод денежных средств со счета»); real history has an executed positive RUB `INP_MULTI`
  (checked 2026-11-04). The broker mapping keeps them as `OTHER` (stored operations are not re-synced);
  `OperationLedger` counts them by `rawType` as deposits and withdrawals, both in the cash-flow summary and in the
  external flows used by XIRR and TWR.
- Keep explicit zero bond `current_nkd` distinct from missing data. Legacy nulls may represent either; the digest
  excludes incomplete duration scenarios rather than assuming zero accrual.
- Bond trade `OperationItem.price` is in points (currency `pt.`, percent of nominal), not money.
- `total_amount_currencies` is the cash part of the portfolio requested in RUB (matches the T-Bank app, 2026-10-31).
  Preserve its presence independently of `total_amount_portfolio`: a valid explicit zero is observed, an absent or
  invalid value is not. The nonnullable amounts retain their zero fallback for legacy consumers.

- `Account.type` maps to `BrokerAccountType`: TINKOFF → `BROKERAGE`, TINKOFF_IIS → `IIS`, INVEST_BOX → `INVEST_BOX`,
  DFA → `DFA`; unknown future values → `OTHER`. Stored broker type is refreshed on account sync.
- DFA accounts may have no positions and both `cashObserved` and `totalValueObserved` false (verified 2026-12-12).
  Zero fallbacks do not prove the account is empty. DFA holdings can have UIDs that `InstrumentsService` cannot
  resolve. DFA renders as «ЦФА» and is excluded from portfolio consistency warnings and policy checks.
  Invest Box is excluded from policy what-if checks.
- Executed `BROKER_FEE` operations have `instrument_uid` and `parent_broker_op_id` resolving to a same-account BUY/SELL.
  Actual fee calculation links by `Operation.parentBrokerOpId`; only executed fees and trades in RUB are included.
- After resolving current holdings and the replaced window, PortfolioSync retries up to three missing
  historical trade or principal UIDs across non-DFA accounts per sync. Rotate past failures, require
  an exact UID match and keep historical entries out of the current holdings map.
- A historical operation UID can return NOT_FOUND while GetInstrumentBy via FIGI and position UID
  returns a different UID matching FIGI, position UID, asset UID and kind. This does not prove a
  dated conversion or the original trading board. Never use that response as the historical row.
- Contract 1.51 GetAssetFundamentals takes up to 100 asset UIDs per request. Match each response
  by asset_uid. Revenue, EBITDA, net income and free cash flow are trailing twelve month (TTM)
  doubles without presence flags. Zero cannot establish a reported zero. Fiscal period dates
  do not establish publication time. Keep these snapshots separate from issuer statements.
- Live public check (2026-12-17): Shares with INSTRUMENT_STATUS_BASE resolved SBER, SBERP,
  X5, PHOR, GAZP and YDEX on TQBR to six distinct asset UIDs. GetAssetFundamentals returned
  all six in RUB, none with fiscal_period_end_date. Two had zero for both EBITDA and FCF.
  Do not assume one asset UID per issuer or complete coverage.

- CandidateInsights loads weekly public TQBR figures without passing holdings or candidate IDs
  to the source. Keep all signs, including losses, unlike the valuation screen. The packaged
  2026-12-17 probe returned 245 usable listings. Bound the catalogue to 500, batch distinct
  asset UIDs by 100 under one 20 s deadline and match listing UID, ticker and ISIN locally.
  Keep these public snapshots separate from both fundamentals and immutable share_screen.
- InstrumentsService.Bonds(BASE) includes foreign nominal issues quoted in RUB and
  TQCB government issuers (verified 2026-12-17). Check nominal.currency, sector and
  ISS security type. Match OFZ by ticker, which differs from the rating ISIN.
- Etfs(BASE) on 2026-12-17 included 41 buyable RUB TQBR listings plus SPBRU and
  ZPIF_OTC. Only six TQBR listings had positive fixed_commission. Treat zero as
  unknown and compare only within that field. Contract 1.51 does not document its unit.
  Do not equate it with AssetEtf.total_expense. GOLD and OBLG had focus_type=equity
  despite different MOEX names. Do not infer holdings or allocation from focus_type.
