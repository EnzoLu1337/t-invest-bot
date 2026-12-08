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
- Trading dates are Moscow dates: use `Instant.moscowDate()`.
- Rounding for display happens only in rendering code.
- Compare policy credit ratings as `CreditRating`, not as strings: higher credit quality compares greater.
  `CreditRating.parse` normalizes supported Russian national-scale agency affixes and returns `null` for unknown grades.
