# Investment policy, profiles, and what-if checks

- `config/policy.yaml` is the active policy for its own installation. Change approval or risk limits only
  at the owner's request. Keep `config/policy.example.yaml` in draft for examples and synthetic digest tests.
  The VM reads its own mounted file. Replacing the image does not change it. After a policy-only change,
  check the active path and mounted bytes, not the status in an earlier review archive.
- DigestTrades currently marks every proposed BUY as before a possible catalyst. Disabling pre-catalyst
  buys therefore blocks all sized buys. A HIGH threshold leaves the evidence and sizing gates in place.
  Allocation bands and drawdown are signals. ProForma enforces the post-plan cash minimum independently.
  The broker's total_amount_currencies is one cash-class balance including RUB, not a separate FX target.
- `FilePolicySource` and `FileOverridesSource` accept filesystem `Path` values and re-read their files on every load; they do not resolve Spring `classpath:` resources. Policy and override YAML reject unknown keys; parser diagnostics are Russian and name the path. Keep all numeric YAML scalars as text and parse money, rates, ratios and prices as `BigDecimal`; never use `Double`.
- Instrument overrides are optional corrections, not the source of regular instrument facts. Automatic profile facts
  retain their `ProfileSource` and `asOf` provenance. Do not fill unknown ratings, issuer groups or bond features by guess.
- `/portfolio` renders policy deviations only for eligible accounts; missing/invalid policy is visible and must never
  be presented as loaded. Unvalued positions are excluded from policy checks and listed explicitly. Show an absent
  asset class as zero only with a complete valuation; otherwise keep it unknown. In policy warnings, resolve position
  UIDs to tickers. A `uid:` issuer key is a fallback, not an issuer name: mark it unknown and add the ticker if known.
  `ProfileBuilder` also uses numeric emitter IDs as issuer group keys. `PolicyCheck` aggregates by this key, so
  keep it intact for calculations and resolve any display label separately, accounting for multiple issues per group.
- The Bank of Russia rating repository (`https://ratings.cbr.ru/`, checked 2026-12-12) returned issue-level
  records for three distinct ISINs via the public quick search in a clean browser. The form loads results
  dynamically and can require CAPTCHA; this is not a documented integration API. A stateless form POST returned
  `invalid_csrf`; use normal browser interaction only and stop on manual challenges. Per stage 1 §7.5 the public
  repository is informational, not agency confirmation for BUY. A failed search is not evidence
  of an unrated issue. Check the exact ISIN, object type, agency, scale and latest action (including withdrawals).
  The date shown is the press release publication date. Preserve the original grade: `AAA(ru.sf)` on structured
  finance instruments is a different scale from `AAA(RU)`. Never silently collapse them into one policy grade.
- NKR (verified 2026-12-13): `ratings.ru` publishes issue assignments with `.npr-date`, a two-cell
  `ISIN` table row and adjacent `.npr-left > .npr-l-p` paragraphs naming the exact issue and its grade.
  A release can rate both issuer and issue. Never use the headline or issuer paragraph alone.
  Stage 1 §7.5 refreshes confirmation after 90 days or an action change; §8 caps profile research at
  10 queries per week. Daily CBR checks are separate from agency research.
- The digest suppresses share-based deviations when cash or a material position cannot be valued, and drawdown
  when the current total was not observed. Mark such checks as partial; independent holding checks can still be shown.
  This filtering does not change `/portfolio` or `/check`.
- `/check` is read-only what-if calculation. Never add a broker order/write method. Unknown corporate-bond rating,
  unknown bond features, insufficient liquidity, and qualified-investor restrictions remain hard blocks.
  Recheck a suggested bond's nominal, currency and board after sync before converting clean points.
  Cancellation and unchanged follow-up decisions cannot authorize fresh screening defaults.
- For a single `/check`, `TradeOutcome.amountRub` already includes commission (gross plus fee for a buy,
  gross minus fee for a sale). Use the allowed `outcome.lots`, not requested `trade.lots`, for cash flows.
  `ProForma` checks held whole lots for a sale and skips buy-only gates. `PolicyCheck.issuerGroups` excludes
  ETFs and government bonds; use the same grouping for before/after exposure and never label a fallback as known.
- `ProForma` checks concentration across the entire account, not just the traded instrument. An unrelated
  position can block a buy. Notes about the affordable candidate do not establish which constraints bind at
  the next lot. Use the same price and snapshot when comparing quantities. `FactorTags.of` maps `financial`
  to both `BANKS` and `RATE_SENSITIVE` unless profile tags are overridden; display BANKS as «Финансовый сектор».
  FinancialIssuers separately groups direct shares and corporate debt by MOEX EMITTER_ID. Only use
  ProfileSource.MOEX_ISS here. Numeric overrides, names and tickers cannot establish legal identity.
  Keep unclassified financial holdings visible. Do not infer indirect exposure via funds or holdings.
  Verify new IDs using MOEX ISS securities description and record the security and date in the mapping.
- Digest recommendations use the immutable facts of the issuing run. Stage journal rows
  together with the archive under the date lock. Reports include published REVIEW and OFFICIAL
  history. For official decisions and sandbox eligibility apply OFFICIAL/SENT to the issue and
  every trigger, review and close before folding by UID. Blocked rows retain prior state.
  Never join evidence across runs by fact id. Keep a bond's dirty RUB reference distinct from
  clean POINT limits. Check the exact instrument, board, date, current nominal, accrued interest,
  tick and budget before persisting a new sandbox intent. Never infer units for an old receipt.
  A legacy false shadow_order.bond flag needs an issuance check by run and UID (migration 058).
  DigestTrades uses a current reconciled RUB holding and the expected MOEX close.
  Use TQBR RUB-per-piece levels only. Keep the snapshot price separate from
  BUY at the upper and SELL at the lower bound. Replay complete subsequent
  main sessions through expiry, including sold-out positions. The 19:00 MSK
  observation is a confirmation boundary, never an intraday execution price.
  A missing session delays reconciliation. Use only delivered trigger rows.
  Conditional dividend events require successful, unambiguous exact-UID calendar
  checks. Use EventHistory revisions at detected time for same-record-date
  regular RUB changes and explicit cancellations only. A missing row is not a cancellation.
  Stage TradeReview with the issuing run id resolved locally. Publish it only with
  the final SENT transition. Recalculate account cash after excluding invalid reviews.
  Reconfirmation preserves original issue time and execution history. Repeated BUY
  needs a newer scoped observation and a different normalized rationale.
  A sale needs LIMIT_EXCESS for the same instrument and account. Require the actual
  valuation statement to cite class-specific proof. Shares use positive broker P/E
  or dividend yield. Funds use a current RUB-per-unit close. Fixed-rate bonds need
  same-day issue and matching curve yields. Match a held issue to the reference
  tenor by local duration and a candidate to its own scoped curve observation.
  Apply per-piece accrued interest exactly once.
  Match operations strictly after the official run finished_at, including sold-out UIDs.
  Preserve the close reason from its own SENT run. EXPIRED and INVALIDATED have no
  quantity or price. EXECUTED needs positive quantity but may lack a RUB price. Never
  record bond points as a RUB execution price. Block competing proposals while the original is pending.
  Archive dated BondWatch reminders separately from decisions. Only a standalone reminder
  may become a WATCH row. Keep all review explanations, reject conflicting actions or accounts
  before sizing, and stage at most one lifecycle row per UID per run. A reminder never changes
  a user watch or implies exercise.
- Score direction and excess over the signed benchmark separately. A tie is not a win.
  Keep price-only bonds and unconfirmed conditional entries out of both denominators.
  A trigger alone has no entry price. Use the same Moscow day for an entry and its
  index, before the endpoint. Never construct an inverse portfolio for SELL drawdown.
  A sandbox price comparison needs a unique matched official RUB receipt with verified
  instrument, units, side, limit, execution day and quantity. Exclude fees, taxes and
  distributions from this explicitly gross figure. Never call it portfolio income.
  A conditional fill must follow the actual OFFICIAL trigger and its publication.
  Load InstrumentActionsSource once per snapshot. Fail closed on unknown actions
  or a split in (issue Moscow date, first common endpoint Moscow date]. Preserve
  the card and receipt, count unverifiedUnits separately from missing prices.
- Combined plans require one decision per UID. The long-only concentration search and
  lowest-priority cash trimming assume independent sale proceeds. Never accept overrides
  directly from a proposed trade. TradePlan needs filtered local evidence and a reconciled
  account. Its output alone does not establish thesis consistency or authorize publication.
- In `ProForma`, the hypothetical sale price determines proceeds. Value the unsold quantity at its proportional
  snapshot value; do not subtract sale proceeds from the position's snapshot value.
- Do not expose internal exceptions, policy file contents, or source response bodies in bot replies. Escape dynamic text
  as Telegram HTML; only `BrokerException` messages may be shown, escaped.
- Docker mounts `./config:/app/config:ro`. Never put secrets in policy files, tests, or logs.

- Keep MOEXBMI screening read-only. Derive share need from the largest eligible saved account,
  suppress incomplete or stale inputs, and recheck all held and watched listings plus current
  exclusions and hard exposure limits before display. Keep the public shortlist independent of
  holdings. Never promote a screening score to a purchase decision or mutate manual watches.
  Compare broker ROE and yield within each native field only, without inferring their display scale.
  A nonempty non-default shortlist without any usable listing and turnover window
  must not consume the week. Retain the worker cooldown. An empty shortlist or a
  fully screened set rejected by policy or liquidity may finish with zero picks.
  The 250-session drawdown flag is risk only. Exclude it from all share scores, including
  saved screens, comparisons and review evidence. See docs/policy.md for ranking windows.
- Weekly share, bond and fund screens share one candidate budget. Count saved rows even when the
  current report hides them. Keep issue lookups independent of holdings and watchlists.
  `FinancialReviewJob` calls `ShareIdeas.report(start = true)` after the two financial refreshes.
  With automatic digests and financial scheduling enabled the weekday 19:10 Moscow
  catch-up queues only selection on the same worker. Preserve cooldowns and daily
  reuse. Neither the digest nor this catch-up may run a second model call.
  Keep screen-only evidence bounded and scoped to eligible accounts. An optional
  screen must fit the provider input limit locally before the single DIGEST call.
  Screen-only aliases never grant BUY eligibility or allocate a /why number.
  Use only active real non-DFA accounts for weekly selection, exclusions and candidate bindings.
  Sandbox snapshots live separately. A missing real snapshot must still block selection.
  Check both admission and completion of the asynchronous screen worker. An empty weekly
  table alone cannot distinguish a skipped run, a failed source and an absent schedule.
  Recheck saved candidates against the current universe, bond board and qualification rule
  when projecting review evidence and purchase bindings. Keep the original screen for history.
  Test review visibility with more holdings than the candidate limit. Check the
  archived list and encoded request separately from the weekly selection budget.
  For TQCB require current agency evidence for the exact ISIN at selection and on display.
  Do not enable ratings implicitly. With ratings off skip TQCB, and keep TQOB independent.
  Reuse IssueRatingSync for the daily gate and shared reservation of agency lookups.
- Fund screening uses the FUNDS allocation and the same turnover floor as ETF checks in
  PolicyCheck. Rank the public TQBR catalogue before private exclusions. Use factor tags
  from FactorTags.forFund unless overridden. Do not assign fund holdings to direct issuers.
  A total absence of valid 20-session windows must not consume the weekly fund screen.
- CandidateResearch runs independently of free weekly slots. Keep /ideas offline. Save at most
  one exact match per instrument and Moscow day. Require the previous trading date and matching
  bond maturity. A missing, conflicting, stale or inactive row gives no verdict. Keep cooldowns
  separate from immutable selections and manual watches. Check both UID and ISIN on selection
  and display. Candidate review failures must not defer weekly selection or vice versa.
- CandidateDecisions computes transient /ideas research outcomes from the same CandidateFacts
  as the details. Keep these separate from digest-watch-v3, which permits at most three
  watch entries and requires digest evidence. Only persisted exchange exclusions carry
  cooldowns. Missing or contested data must never mutate watches or release weekly slots.
  Recheck bond duration against the current policy horizon, since fitsHorizon is historical.
