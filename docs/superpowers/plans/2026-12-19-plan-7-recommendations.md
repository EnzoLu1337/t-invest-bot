# Plan 7. Recommendations and evidence

**Status: complete.** This is a historical implementation record. Use
`2026-12-21-current-roadmap.md` for current work.

Scope: [Stage 1](../specs/2026-10-29-invest-bot-digest-design.md) §§8–14.
Use the [coverage map](2026-12-19-stage-1-coverage.md) for other remaining work.
Keep broker access read-only. Do not send a new category of private data to a provider.

## Delivery sequence

1. [x] Make previous watch commentary inspectable. Read only fully delivered official
   observations. Keep exact archive references and separate same-ticker instruments by UID.
   Use /why and /digest fresh to verify read and research paths independently.
2. [x] Validate joint sizing and tactical constraints on synthetic account facts.
   Bound running time for large lots. Replay entry conditions, partial fills,
   invalidation and expiry from dated observations. This is pure analytics only.
3. [x] Persist non-trading thesis versions and transitions with original archive evidence.
   Test reconfirmation, changed terms, expiry, blocked proposals, duplicate publication,
   preview isolation and recovery after partial delivery against disposable PostgreSQL.
4. [x] Bind validated decisions to the digest. NOW for held RUB instruments, joint sizing,
   /why 4–6, operation replay and expiry are wired in 041–042. TQBR entry ranges, price invalidation and
   delivered triggers use 043–045. Dividend changes, explicit cancellation, reconfirmation,
   modification and repeated-buy checks use DividendSignals, DigestTrades and
   migration 046. Prior-term display is implemented. Positive current-week T-Invest
   P/E is now a supported share valuation source. More valuation sources remain an explicit boundary for future work. Collect current positions, instrument-specific
   valuation evidence, compatible price units, benchmark snapshots and recent operations.
   Recheck previous terms against dated evidence. Render accepted lots, commission-inclusive
   budgets, remaining cash, blocked reasons, review alerts and sources. Reuse /why.
5. [x] Exercise the complete official path with synthetic providers and accounts, then check
   owner-private Telegram commands without enabling new outbound data or broker permissions.
   Preserve stored delivery on restart. Update coverage and handoff with observed results.

   The Spring/PostgreSQL integration path covers an official SENT run, validated
   recommendation persistence, `/why` reads, duplicate suppression and preview isolation.
   Share BUY valuation accepts a positive current-week T-Invest P/E fact scoped to the
   held share. Missing, stale or non-positive fundamentals remain blocked. The current
   implementation also accepts instrument-specific bond valuation evidence and does not
   use P/E as a bond substitute.

## Acceptance boundaries

- A manual observation is never promoted into a BUY by replay. A screen score alone
  cannot establish a thesis. A BLOCKED decision must leave the previous active row intact.
- A preview cannot issue, retire, cancel or reconfirm a recommendation. Uncertain delivery
  must not cause another provider call, duplicate update or resend.
- No price approximation from a daily close when a session high or low is needed.
  Keep bond points, dirty values and prices per share separate.
- A research retry cannot bypass daily accounting. Keep identifiers, execution records,
  local calculation inputs and archived chat data outside provider requests.
