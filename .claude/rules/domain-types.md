---
paths:
  - "domain/**"
  - "analytics/**"
  - "digest/**"
---

# Domain value types (spec §6.4)

- Money is `Money(BigDecimal, CurrencyCode)`, scale 9, HALF_EVEN. Never use `Double`/`Float` for money, prices, yields or shares.
- Analytics computes exp, ln, non-integer powers and square roots of decimals with
  `ru.enzolu.invest.analytics.math.BigMath` (34 significant digits, `BigMath.MC`), never with `kotlin.math` on doubles.
- Mixing currencies throws; convert only through `FxRate.convert`.
- A position's market value and accrued interest may be in different currencies: never add them unchecked; convert
  each part, or treat the sum (dirty value, dirty price) as not computable.
- Fractions are `Ratio` (0.175 = 17.5 %); differences of percentage-valued quantities are `Pp`. Never return a raw
  `BigDecimal` "percent" from analytics.
- Bond prices are `BondPrice` in percent of the current nominal; cash value = `cleanValue(nominal)` + accrued interest.
- Prices carry `PriceBasis` and `asOf`; code that compares prices must check both.
- Instrument identity is `InstrumentUid` (T-Invest instrument_uid). Tickers are display data and may be ambiguous.
  An empty model-facing instrument code can be intentional. For blocked review drafts and WATCH/HOLD
  explanations, use the local display code only with a unique reference, UID and matching account holding
  in that run. Mark omitted archived assessments explicitly without rebuilding them from later data. Never widen
  the model code allowlist, infer a ticker from prose or use the display fallback for trade sizing.
  A fund can have distinct UIDs on `TQTF` and `TQBR` with the same ticker and ISIN. Equal ISIN and matching
  totals can flag a reconciliation candidate, not establish a dated transfer or interchangeable trading venues.
  A historical position also needs evidence of any splits, conversions or transfers, not just net executed trades.
  `InstrumentHistory` applies only dated owner-supplied whole-issue events from `instrument-actions.yaml`
  beside the overrides file. Reconcile open quantity at snapshot time per account. A reverse split can leave
  fractional FIFO lots while the aggregate holding is whole: keep an exact shared denominator, and reject
  unknown fractional settlements at the position level. Never apply UID replacements to market series or policy.
  For same-UID splits use the Moscow trading day, not the UTC date. Compare raw closes on the last bar's
  unit basis using old/new units over (start, end]. Never rescale turnover or stored bars. Keep both raw
  closes and the ratio in the archive; omit cross-split dividend scenarios and snapshot price attribution.
  The close pair can be newer than the intraday portfolio snapshot. For snapshot attribution check actual
  instants in (previous.takenAt, current.takenAt], not just trading dates.
- Trading dates are Moscow dates: use `Instant.moscowDate()`.
- `SnapshotComparison` selects one contiguous suffix for both reports, including benchmarks and drawdown.
  Use executed transfers in `(start.takenAt, end.takenAt]`; skip neither a bad interval nor a zero base.
  Pre-flag reconciliation corroborates stored totals with available components only. It cannot establish a
  missing bond accrual, ownership, a complete operation history or a basis for price attribution.
- For dividends, changes to `close` and `createdAt` alone are not payout revisions. Treat conflicting closes
  within one check as ambiguous. `CorporateCoverage.AMBIGUOUS` counts as a completed full-window check,
  not as reliable terms; keep the diagnostic visible.
  Mini App payout dates come from `EventHistory.active`. Reference rows can include former or cancelled
  terms. In revision history keep missing, cancelled and conflicting observations distinct, and show
  unknown terms as unknown rather than substituting the history key or detection date.
- Historical dividend estimates and quantity replay require `PortfolioConsistency.check` to return both
  `ok` and `totalChecked` for their snapshot evidence. `ok` alone also accepts mixed-currency snapshots
  whose totals could not be checked. Never take an absent position in such a snapshot as proof of zero units.
  `/dividends` alone can show a separate legacy scenario from forward replay of all locally stored trades
  corroborated by old holdings. A missing flag is legacy only before its own `snapshotFlags()` boundary.
  Never promote flags, infer an opening balance from those snapshots or send scenarios to matching,
  expected cash, income totals or the digest. A reference-only monthly subtotal must stay separate from
  estimates based on historical holdings and conditional retention. The 90-day dividend preview spans today
  and 89 preceding Moscow dates, including prior-year credits. `AccountCalendar.booked` itself is YTD only.
- A dividend credit can precede the scheduled payment by more than seven days (observed 2026-12-15).
  Keep the strict matching window. A positive executed dividend for the same account, UID and currency from
  the Moscow record day until the window opens can suppress a duplicate forecast, never prove entitlement
  or a link. Preserve independent in-window matches, the schedule date and actual booked income.
- Of the calendar commands, only owner `/dividends` can refresh the portfolio. Under the `PortfolioSync` lock,
  reuse complete same-Moscow-day snapshots for less than 15 minutes. Require `consistency.ok` as in
  `CalendarAccount.snapshotCoverage` before reuse and after refresh: instrument resolution can fail without
  throwing from `syncAll`. Back off for a minute on partial results or errors. Account discovery and new
  credits wait for the next sync. Keep schedule reads and other calendar consumers independent of that refresh.
- `/income` uses executed signed payments through the snapshot. The period trading result is closing dirty
  value minus opening dirty value plus signed trade and principal cash. Subtract the period FIFO delta to
  isolate the change in unrealized profit. Do not count principal as income or subtract fees twice.
  Attribute broker fees by unique same-account parent trade, UID and currency. Keep unassigned costs on the
  account. Compare Moscow dates inclusively; prefer checked boundary marks only without later same-day activity.
  Never mix unsupported venues, stale units or incomplete bond accruals into a complete return. Unavailable
  opening quotes need not suppress verified realized trades or cash. Reconstructed marks stay out of TWR and LLM.
  For an unchanged balance without FIFO history require checked observations on both sides
  of the requested period, equal quantities throughout and no unresolved intervening movement.
  Suppress XIRR when a reflected nonzero external payment lacks a base-currency equivalent.
  Keep TWR independent. Select accounts by exact local reference before paging. A legacy name
  must be unique. Check row, period and account completeness independently. An alternative
  interval needs two checked boundaries and a fresh complete calculation over those dates.
  The Mini App defaults to the full retained operation history. Compare the selected dates
  with the digest snapshot interval before investigating differences. `FinancialPeriod.total`
  requires both a gap-free period and a net result for every row in that currency.
  `PeriodMovement` classifies executed margin as signed account cash, separate from fees,
  security rankings and quantity replay. Preserve grouped unresolved movements by currency and date.
  The independent snapshot result uses checked, unrecovered endpoints, reconciled cash and
  signed external flows strictly after the opening cutoff through the closing cutoff.
  A partial breakdown or disagreement between totals must never get a complete badge.
  After a recorded amortization, value an unchanged open bond only from checked snapshots at both boundaries
  with accrued interest. Never use recovered marks or today's nominal for that history. Leave FIFO cost unknown.
  For shares and ETFs without unit actions, allow a sale from a previously established flat balance only
  when the next trade covers the short in full on the same Moscow day. Keep FIFO order and reconcile all
  checkpoints. Reject opening sales without prior history, oversells from long and overnight shorts.
- Rounding for display happens only in rendering code.
- Compare policy credit ratings as `CreditRating`, not as strings: higher credit quality compares greater.
  `CreditRating.parse` normalizes supported Russian national-scale agency affixes and returns `null` for unknown grades.
