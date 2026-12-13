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
- A stored snapshot alone does not prove that operations were fetched. `TinvestBroker.portfolio` timestamps the
  response after the RPC, later than collection start. Request operations through at least `takenAt`. Persist
  `operationsSynced` only after successful replacement; false on old rows and failed refreshes. Digest flow and
  trade checks use the right endpoint's coverage and the interval `(previous.takenAt, current.takenAt]`.
- `OperationItem.id` may change over time: operations sync replaces a time window, never merges by id alone.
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
  anything that sums operations uses `EXECUTED` only.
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
