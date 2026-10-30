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
- `OperationItem.id` may change over time: operations sync replaces a time window, never merges by id alone.
- Positions with `instrument_type == "currency"` are cash, not holdings.
- Every call has a 30 s deadline; UNAVAILABLE, DEADLINE_EXCEEDED and RESOURCE_EXHAUSTED retry 3 times with backoff.
- Tests use the in-process gRPC server (`grpc-inprocess`) with fake services; never call the real API in tests.
- Unverified until checked on real data (plan 2 header): bond `current_price` unit, `payment` sign,
  `total_amount_currencies` as the cash part.
