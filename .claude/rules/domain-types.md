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
  A fund can have distinct UIDs on `TQTF` and `TQBR` with the same ticker and ISIN. Equal ISIN and matching
  totals can flag a reconciliation candidate, not establish a dated transfer or interchangeable trading venues.
  A historical position also needs evidence of any splits, conversions or transfers, not just net executed trades.
- Trading dates are Moscow dates: use `Instant.moscowDate()`.
- `SnapshotComparison` selects one contiguous suffix for both reports, including benchmarks and drawdown.
  Use executed transfers in `(start.takenAt, end.takenAt]`; skip neither a bad interval nor a zero base.
  Pre-flag reconciliation corroborates stored totals with available components only. It cannot establish a
  missing bond accrual, ownership, a complete operation history or a basis for price attribution.
- Rounding for display happens only in rendering code.
- Compare policy credit ratings as `CreditRating`, not as strings: higher credit quality compares greater.
  `CreditRating.parse` normalizes supported Russian national-scale agency affixes and returns `null` for unknown grades.
