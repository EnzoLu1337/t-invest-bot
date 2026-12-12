# Investment policy, profiles, and what-if checks

- `config/policy.yaml` is a draft example, not an agreed investment policy. The owner approves it by changing only
  `status: draft` to `status: approved` after reviewing `docs/policy.md`.
- `FilePolicySource` and `FileOverridesSource` accept filesystem `Path` values and re-read their files on every load; they do not resolve Spring `classpath:` resources. Policy and override YAML reject unknown keys; parser diagnostics are Russian and name the path. Keep all numeric YAML scalars as text and parse money, rates, ratios and prices as `BigDecimal`; never use `Double`.
- Instrument overrides are optional corrections, not the source of regular instrument facts. Automatic profile facts
  retain their `ProfileSource` and `asOf` provenance. Do not fill unknown ratings, issuer groups or bond features by guess.
- `/portfolio` renders policy deviations only for eligible accounts; missing/invalid policy is visible and must never
  be presented as loaded. Unvalued positions are excluded from policy checks and listed explicitly. Show an absent
  asset class as zero only with a complete valuation; otherwise keep it unknown. In policy warnings, resolve position
  UIDs to tickers. A `uid:` issuer key is a fallback, not an issuer name: mark it unknown and add the ticker if known.
  `ProfileBuilder` also uses numeric emitter IDs as issuer group keys. `PolicyCheck` aggregates by this key, so
  keep it intact for calculations and resolve any display label separately, accounting for multiple issues per group.
- The Bank of Russia rating repository (`https://ratings.cbr.ru/`, checked 2026-12-12) offers ISIN search for
  financial instruments and covers withdrawals as well as assignments. This is not a verified API. Do not infer
  a bond's current rating from an issuer rating or a historical action without checking issue, scale and status.
- The digest suppresses share-based deviations when cash or a material position cannot be valued, and drawdown
  when the current total was not observed. Mark such checks as partial; independent holding checks can still be shown.
  This filtering does not change `/portfolio` or `/check`.
- `/check` is read-only what-if calculation. Never add a broker order/write method. Unknown corporate-bond rating,
  unknown bond features, insufficient liquidity, and qualified-investor restrictions remain hard blocks.
- In `ProForma`, the hypothetical sale price determines proceeds. Value the unsold quantity at its proportional
  snapshot value; do not subtract sale proceeds from the position's snapshot value.
- Do not expose internal exceptions, policy file contents, or source response bodies in bot replies. Escape dynamic text
  as Telegram HTML; only `BrokerException` messages may be shown, escaped.
- Docker mounts `./config:/app/config:ro`. Never put secrets in policy files, tests, or logs.
