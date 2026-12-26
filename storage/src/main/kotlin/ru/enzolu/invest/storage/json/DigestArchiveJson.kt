package ru.enzolu.invest.storage.json

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.ComparisonFact
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.price.PriceBasis
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ResearchReplay
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.TradeClose
import ru.enzolu.invest.domain.digest.TradeReview
import ru.enzolu.invest.domain.digest.TradeTrigger
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.StoredReview
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.FeedState
import ru.enzolu.invest.domain.review.ReviewAnalysis
import ru.enzolu.invest.domain.review.ReviewArchiveState
import ru.enzolu.invest.domain.review.ReviewNews
import ru.enzolu.invest.domain.review.ValidationFailure
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRunStatus

internal object DigestArchiveJson {
    fun researchReplay(json: String): ResearchReplay? {
        val root = Json.parseToJsonElement(json).jsonObject
        val row = root["researchReplay"]?.takeUnless { it is JsonNull }?.jsonObject ?: return null
        return ResearchReplay(
            Instant.parse(row.text("capturedAt")),
            row.text("inputFingerprint"),
            row["lines"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            row["verifiedFactIds"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
            row["withheldFactIds"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
        )
    }

    fun storedReview(json: String): StoredReview? {
        val root = Json.parseToJsonElement(json).jsonObject
        val row = root["reviewReport"]?.takeUnless { it is JsonNull }?.jsonObject ?: return null
        val status = ReviewRunStatus.valueOf(row.text("status"))
        val report = ReviewArchiveState(
            runId = row.text("runId").toLong(),
            capturedAt = Instant.parse(row.text("capturedAt")),
            status = status,
            analysis = if (status == ReviewRunStatus.SUCCEEDED) readAnalysis(root) else null,
            transport = ru.enzolu.invest.domain.review.ReviewTransport.entries
                .firstOrNull { it.name == row.optional("transport") } ?: ru.enzolu.invest.domain.review.ReviewTransport.UNKNOWN,
            candidatesRequested = row.optional("candidatesRequested")?.toBooleanStrictOrNull(),
            news = (row["news"] as? JsonObject)?.let { sources ->
                runCatching { ReviewNews(FeedState.valueOf(sources.text("exchange")),
                    FeedState.valueOf(sources.text("centralBank"))) }.getOrNull()
            },
            coverage = ReviewCoverage.valueOf(row.text("coverage")),
            evidence = row["evidence"]?.jsonArray?.map { reviewEvidence(it.jsonObject) }.orEmpty(),
            candidates = row["candidates"]?.jsonArray?.map { reviewCandidate(it.jsonObject) }.orEmpty(),
            decisions = row["decisions"]?.jsonArray?.map { reviewDecision(it.jsonObject) }.orEmpty(),
            gaps = row["gaps"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            reminders = row["reminders"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            screenMessage = row.optional("screenMessage"),
            tradeAssessment = (row["tradeAssessment"] as? JsonArray)?.map { it.jsonPrimitive.content },
            blockedReason = row.optional("blockedReason"),
            attempt = row["attempt"]?.jsonPrimitive?.content?.toInt() ?: 1,
            draftPolicy = row.optional("draftPolicy")?.toBooleanStrictOrNull() ?: false,
            marketNewsEnabled = row.optional("marketNewsEnabled")?.toBooleanStrictOrNull() ?: true,
            validationFailure = (row["validationFailure"] as? JsonObject)?.let { failure ->
                runCatching {
                    ValidationFailure(failure.text("code"), failure.text("section"), failure.optional("ordinal")?.toInt())
                }.getOrNull()
            },
        ).report()
        val facts = if (status != ReviewRunStatus.SUCCEEDED) emptyList() else {
            val rows = (root["factSheet"] as? JsonObject)?.get("facts") as? JsonArray
            rows.orEmpty().mapNotNull { runCatching { readFact(it.jsonObject) }.getOrNull() }
        }
        return StoredReview(report, facts)
    }

    // Read the original validated commentary, including archives predating the review UI.
    private fun readAnalysis(root: JsonObject): ReviewAnalysis? {
        val decision = (root["commentary"] as? JsonObject)?.get("decision") as? JsonObject ?: return null
        return runCatching {
            fun statements(key: String) = decision.getValue(key).jsonArray.map { readStatement(it.jsonObject) }
            val watch = decision.getValue("watch").jsonArray.map { entry ->
                val row = entry.jsonObject
                WatchEntry(row.text("instrumentRef"), readStatement(row.getValue("reason").jsonObject),
                    readStatement(row.getValue("counterArgument").jsonObject),
                    readStatement(row.getValue("uncertainty").jsonObject))
            }
            ReviewAnalysis(statements("headline"), statements("changes"), watch)
        }.getOrNull()
    }

    fun observation(json: String, number: Int, day: LocalDate, previous: LocalDate?): DigestObservation? {
        val root = Json.parseToJsonElement(json).jsonObject
        if (root.text("schemaVersion") !in setOf("1", "2", "3", "4")) return null
        val watch = root["commentary"]?.jsonObject?.get("decision")?.jsonObject?.get("watch")
            ?.jsonArray?.getOrNull(number - 1)?.jsonObject ?: return null
        val sheet = root.getValue("factSheet").jsonObject
        val ref = watch.text("instrumentRef")
        val code = sheet.getValue("instruments").jsonArray.singleOrNull { it.jsonObject.text("ref") == ref }
            ?.jsonObject?.text("code") ?: return null
        fun statement(key: String) = watch.getValue(key).jsonObject.let {
            EvidenceStatement(it.text("text"), it.ids("evidence"))
        }
        val entry = WatchEntry(ref, statement("reason"), statement("counterArgument"), statement("uncertainty"))
        return evidence(sheet, day, code, entry, previous)
    }

    /** History rows have no ordinal namespace. Resolve only their own archived UID and evidence. */
    fun recommendationEvidence(
        json: String, day: LocalDate, draft: RecommendationDraft, reviewRunId: Long? = null,
    ): DigestObservation? {
        val root = Json.parseToJsonElement(json).jsonObject
        val sheet = root["factSheet"] as? JsonObject ?: return null
        if (sheet.optional("date") != day.toString()) return null
        val state = root["runState"] as? JsonObject ?: return null
        val uids = state["instrumentUids"] as? JsonObject ?: return null
        val ref = uids.entries.singleOrNull { it.value.jsonPrimitive.contentOrNull == draft.uid.value }?.key ?: return null
        val archived = state["recommendations"]?.jsonArray?.map { it.jsonObject }
            ?.singleOrNull { it.optional("uid") == draft.uid.value } ?: return null
        if (archived.optional("code") != draft.code || archived.optional("action") != draft.action.name ||
            archived.ids("evidence") != draft.evidence) return null
        val terms = draft.trade
        val trade = archived["trade"] as? JsonObject
        if (trade?.optional("accountRef") != terms?.accountRef ||
            trade?.optional("accountId") != terms?.accountId?.toString()) return null
        val instruments = sheet.getValue("instruments").jsonArray.map { it.jsonObject }
        if (instruments.singleOrNull { it.optional("ref") == ref }?.optional("code") != draft.code) return null
        val ids = sheet.getValue("facts").jsonArray.map { it.jsonObject.text("id") }
        if (ids.distinct().size != ids.size) return null
        val entry = WatchEntry("", EvidenceStatement(draft.reason, draft.evidence),
            EvidenceStatement(draft.counterArgument, draft.evidence), EvidenceStatement(draft.uncertainty, draft.evidence))
        val observation = evidence(sheet, day, draft.code, entry, null) ?: return null
        if (reviewRunId != null && draft.isReviewWatch) {
            if (archived != recommendation(draft)) return null
            return when (root["reviewReport"]) {
                null, JsonNull -> legacyObservation(root, draft, observation, ref)
                is JsonObject -> reviewObservation(root, reviewRunId, draft, observation, ref, uids)
                else -> null
            }
        }
        if (observation.facts.any { fact ->
                (terms != null && fact.accountRef != null && fact.accountRef != terms.accountRef) ||
                    (fact.instrumentRef != null && fact.instrumentRef != ref)
            }) return null
        return observation.copy(recommendation = draft)
    }

    /** Before saved review reports there was no decision to bind a peer or disambiguate accounts. */
    private fun legacyObservation(
        root: JsonObject, draft: RecommendationDraft, observation: DigestObservation, ref: String,
    ): DigestObservation? {
        val decision = (root["commentary"] as? JsonObject)?.get("decision") as? JsonObject ?: return null
        if (decision["review"]?.jsonArray?.isNotEmpty() == true) return null
        val sheet = root.getValue("factSheet").jsonObject
        val account = sheet.getValue("accounts").jsonArray.singleOrNull()?.jsonObject?.text("ref") ?: return null
        if (observation.facts.any { (it.accountRef != null && it.accountRef != account) ||
                (it.instrumentRef != null && it.instrumentRef != ref) }) return null
        val direct = observation.facts.filter { it.id in draft.evidence }
        if (direct.isEmpty() || direct.any { it.instrumentRef != ref || it.metric.localOnly }) return null
        return observation.copy(facts = direct, recommendation = draft)
    }

    /** Verify the whole dependency graph, but only expose the facts the review actually cited. */
    private fun reviewObservation(
        root: JsonObject, runId: Long, draft: RecommendationDraft, observation: DigestObservation,
        ref: String, uids: JsonObject,
    ): DigestObservation? {
        val report = root.getValue("reviewReport").jsonObject
        if (report.text("runId") != runId.toString() || report.text("status") != ReviewRunStatus.SUCCEEDED.name) return null
        val rows = report.getValue("decisions").jsonArray
        if (rows != root.getValue("commentary").jsonObject.getValue("decision").jsonObject["review"]) return null
        val decision = rows.singleOrNull { it.jsonObject.text("instrumentRef") == ref }
            ?.let { reviewDecision(it.jsonObject) } ?: return null
        if (decision.action != ReviewAction.WATCH || decision.replacementInstrumentRef != null ||
            decision.reason.text != draft.reason || decision.counterArgument.text != draft.counterArgument ||
            decision.uncertainty.text != draft.uncertainty) return null
        val statements = listOf(decision.reason, decision.counterArgument, decision.uncertainty)
        if (statements.flatMap { it.evidence }.distinct() != draft.evidence) return null

        val sheet = root.getValue("factSheet").jsonObject
        if (sheet.getValue("accounts").jsonArray.count { it.jsonObject.text("ref") == decision.accountRef } != 1) return null
        if (observation.facts.any { it.accountRef != null && it.accountRef != decision.accountRef }) return null
        val instruments = sheet.getValue("instruments").jsonArray.groupBy { it.jsonObject.text("ref") }
        val uidCounts = uids.values.groupingBy { it.jsonPrimitive.contentOrNull }.eachCount()
        val codes = observation.facts.mapNotNull { it.instrumentRef }.distinct().associateWith { key ->
            val uid = uids.optional(key)?.takeIf { it.isNotBlank() } ?: return null
            if (uidCounts[uid] != 1) return null
            instruments[key]?.singleOrNull()?.jsonObject?.optional("code")?.takeIf { it.isNotBlank() } ?: return null
        }
        val cited = observation.facts.filter { it.id in draft.evidence }
        if (cited.any { it.metric.localOnly }) return null
        val direct = cited.filter { it.instrumentRef == ref }
        if (direct.none { it.id in decision.reason.evidence }) return null
        return observation.copy(
            entry = WatchEntry(ref, decision.reason, decision.counterArgument, decision.uncertainty),
            recommendation = draft,
            facts = direct,
            contextFacts = cited.filter { it.instrumentRef == null },
            comparisonFacts = cited.mapNotNull { fact ->
                val peer = fact.instrumentRef?.takeUnless { it == ref } ?: return@mapNotNull null
                ComparisonFact(codes.getValue(peer), fact)
            },
        )
    }

    fun trade(
        json: String,
        day: LocalDate,
        draft: RecommendationDraft,
        previous: RecommendationDraft? = null,
        reviewKind: ReviewKind? = null,
        reviewReason: EvidenceStatement? = null,
    ): DigestObservation? {
        val root = Json.parseToJsonElement(json).jsonObject
        val sheet = root.getValue("factSheet").jsonObject
        fun statement(text: String) = EvidenceStatement(text, draft.evidence)
        val entry = WatchEntry("", statement(draft.reason), statement(draft.counterArgument), statement(draft.uncertainty))
        return evidence(sheet, day, draft.code, entry, null)?.copy(
            recommendation = draft,
            previousRecommendation = previous,
            reviewKind = reviewKind,
            reviewReason = reviewReason,
        )
    }

    private fun evidence(sheet: JsonObject, day: LocalDate, code: String, entry: WatchEntry, previous: LocalDate?): DigestObservation? {
        val facts = sheet.getValue("facts").jsonArray.associate { it.jsonObject.text("id") to it.jsonObject }
        val pending = ArrayDeque(entry.reason.evidence + entry.counterArgument.evidence + entry.uncertainty.evidence)
        val evidence = linkedMapOf<String, Fact>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (id in evidence) continue
            val fact = readFact(facts[id] ?: return null)
            evidence[id] = fact
            pending.addAll(fact.inputs)
        }
        return DigestObservation(day, code, entry, evidence.values.toList(), previous)
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.optional(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.ids(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun readFact(row: JsonObject): Fact {
        val raw = row.getValue("value").jsonObject
        val value = when (raw.text("type")) {
            "date" -> FactValue.Day(LocalDate.parse(raw.text("date")))
            "decimal" -> FactValue.Decimal(raw.text("amount").toBigDecimal(),
                FactUnit.valueOf(raw.text("unit")), raw.optional("currency")?.let(::CurrencyCode))
            else -> error("Unsupported fact value")
        }
        return Fact(row.text("id"), FactMetric.valueOf(row.text("metric")), value,
            FactSource.valueOf(row.text("source")), LocalDate.parse(row.text("date")),
            row.optional("observedAt")?.let(Instant::parse), row.optional("fetchedAt")?.let(Instant::parse),
            row.optional("priceBasis")?.let(PriceBasis::valueOf), row.optional("accountRef"),
            row.optional("instrumentRef"), row.optional("dimension"), row.optional("formula"), row.ids("inputs"))
    }

    fun encode(archive: DigestArchive): String = Json.encodeToString(
        JsonObject(
            mapOf(
                "schemaVersion" to JsonPrimitive(when {
                    archive.reviewReport != null -> 5
                    archive.hasStructuredState() -> 4
                    archive.researchReplay != null -> 3
                    archive.facts.corporate != null -> 2
                    else -> 1
                }),
                "factSheet" to factSheet(archive),
                "promptVersion" to archive.promptVersion.jsonOrNull(),
                "commentary" to commentary(archive.commentary),
                "researchReplay" to (archive.researchReplay?.let { research(it) as JsonElement } ?: JsonNull),
                "reviewReport" to (archive.reviewReport?.let(::reviewReport) ?: JsonNull),
                "runState" to if (archive.hasStructuredState()) runState(archive) else JsonNull,
            ),
        ),
    )

    private fun DigestArchive.hasStructuredState() = recommendations.isNotEmpty() || tradeCloses.isNotEmpty() ||
        tradeTriggers.isNotEmpty() || tradeReviews.isNotEmpty() || reminders.isNotEmpty()

    private fun runState(value: DigestArchive): JsonObject = buildJsonObject {
        put("reviewed", strings(value.reviewed.map(InstrumentUid::value).sorted()))
        put("instrumentUids", JsonObject(value.instrumentUids.toSortedMap().mapValues { JsonPrimitive(it.value.value) }))
        put("recommendations", JsonArray(value.recommendations.map(::recommendation)))
        put("reminders", JsonArray(value.reminders.map(::recommendation)))
        put("tradeCloses", JsonArray(value.tradeCloses.map(::tradeClose)))
        put("tradeTriggers", JsonArray(value.tradeTriggers.map(::tradeTrigger)))
        put("tradeReviews", JsonArray(value.tradeReviews.map(::tradeReview)))
    }

    private fun recommendation(value: RecommendationDraft): JsonObject = buildJsonObject {
        put("uid", value.uid.value)
        put("code", value.code)
        put("action", value.action.name)
        put("thesis", buildJsonObject {
            put("stance", value.thesis.stance.name)
            put("businessView", value.thesis.businessView)
            put("valuationView", value.thesis.valuationView.jsonOrNull())
            put("horizonDays", value.thesis.horizonDays)
        })
        put("validUntil", value.validUntil.toString())
        put("evidence", strings(value.evidence))
        put("reason", value.reason)
        put("counterArgument", value.counterArgument)
        put("uncertainty", value.uncertainty)
        put("blocks", strings(value.blocks.sorted()))
        put("trade", value.trade?.let { Json.parseToJsonElement(TradeTermsJson.encode(it)) } ?: JsonNull)
    }

    private fun tradeClose(value: TradeClose): JsonObject = buildJsonObject {
        put("issuedRunId", value.issuedRunId)
        put("uid", value.uid.value)
        put("closedAt", value.at.toString())
        put("quantity", value.quantity?.toPlainString().jsonOrNull())
        put("averageRub", value.averageRub?.toPlainString().jsonOrNull())
        put("reason", value.reason.name)
    }

    private fun tradeTrigger(value: TradeTrigger): JsonObject = buildJsonObject {
        put("issuedRunId", value.issuedRunId)
        put("uid", value.uid.value)
        put("confirmedAt", value.at.toString())
    }

    private fun tradeReview(value: TradeReview): JsonObject = buildJsonObject {
        put("issuedRunId", value.issuedRunId)
        put("uid", value.uid.value)
        put("kind", value.kind.name)
        put("reason", value.reason)
        put("evidence", strings(value.evidence))
    }

    private fun research(value: ResearchReplay): JsonObject = buildJsonObject {
        put("capturedAt", value.capturedAt.toString())
        put("inputFingerprint", value.inputFingerprint)
        put("lines", strings(value.lines))
        put("verifiedFactIds", strings(value.verifiedFactIds.sorted()))
        put("withheldFactIds", strings(value.withheldFactIds.sorted()))
    }

    private fun reviewReport(value: ReviewArchiveState): JsonObject = buildJsonObject {
        put("runId", value.runId)
        put("capturedAt", value.capturedAt.toString())
        put("status", value.status.name)
        put("coverage", value.coverage.name)
        put("evidence", JsonArray(value.evidence.map(::reviewEvidence)))
        put("candidates", JsonArray(value.candidates.map(::reviewCandidate)))
        put("decisions", JsonArray(value.decisions.map(::reviewDecision)))
        put("gaps", strings(value.gaps))
        put("reminders", strings(value.reminders))
        value.screenMessage?.let { put("screenMessage", it) }
        value.tradeAssessment?.let { put("tradeAssessment", strings(it)) }
        put("blockedReason", value.blockedReason.jsonOrNull())
        put("attempt", value.attempt)
        put("marketNewsEnabled", value.marketNewsEnabled)
        put("draftPolicy", value.draftPolicy)
        put("transport", value.transport.name)
        value.candidatesRequested?.let { put("candidatesRequested", it) }
        value.news?.let { sources ->
            put("news", buildJsonObject {
                put("exchange", sources.exchange.name)
                put("centralBank", sources.centralBank.name)
            })
        }
        value.validationFailure?.let { failure ->
            put("validationFailure", buildJsonObject {
                put("code", failure.code)
                put("section", failure.section)
                failure.ordinal?.let { put("ordinal", it) }
            })
        }
    }

    private fun reviewEvidence(value: ReviewEvidence): JsonObject = buildJsonObject {
        put("id", value.id)
        put("source", value.source.name)
        put("date", value.date.toString())
        put("accountRef", value.accountRef.jsonOrNull())
        put("instrumentRef", value.instrumentRef.jsonOrNull())
        put("metric", value.metric)
        put("value", value.value?.toPlainString().jsonOrNull())
        put("coverage", value.coverage.name)
    }

    private fun reviewCandidate(value: ReviewCandidate): JsonObject = buildJsonObject {
        put("instrumentRef", value.instrumentRef)
        put("code", value.code)
        put("accountRef", value.accountRef)
        put("held", value.held)
        put("buyAdmitted", value.buyAdmitted)
        put("evidence", JsonArray(value.evidence.map(::reviewEvidence)))
        put("coverage", value.coverage.name)
        put("attributes", JsonObject(value.attributes.toSortedMap().mapValues { (_, attribute) -> JsonPrimitive(attribute) }))
    }

    private fun reviewDecision(value: ReviewDecision): JsonObject = buildJsonObject {
        put("action", value.action.name)
        put("accountRef", value.accountRef)
        put("instrumentRef", value.instrumentRef)
        put("replacementInstrumentRef", value.replacementInstrumentRef.jsonOrNull())
        put("reason", statement(value.reason))
        put("counterArgument", statement(value.counterArgument))
        put("uncertainty", statement(value.uncertainty))
    }

    private fun reviewEvidence(row: JsonObject) = ReviewEvidence(
        id = row.text("id"),
        source = ReviewEvidenceSource.valueOf(row.text("source")),
        date = LocalDate.parse(row.text("date")),
        accountRef = row.optional("accountRef"),
        instrumentRef = row.optional("instrumentRef"),
        metric = row.text("metric"),
        value = row.optional("value")?.toBigDecimal(),
        coverage = ReviewCoverage.valueOf(row.text("coverage")),
    )

    private fun reviewCandidate(row: JsonObject) = ReviewCandidate(
        instrumentRef = row.text("instrumentRef"),
        code = row.text("code"),
        accountRef = row.text("accountRef"),
        held = row.getValue("held").jsonPrimitive.content.toBoolean(),
        buyAdmitted = row.optional("buyAdmitted")?.toBooleanStrictOrNull() ?: false,
        evidence = row["evidence"]?.jsonArray?.map { reviewEvidence(it.jsonObject) }.orEmpty(),
        coverage = ReviewCoverage.valueOf(row.text("coverage")),
        attributes = row["attributes"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
    )

    private fun reviewDecision(row: JsonObject) = ReviewDecision(
        action = ReviewAction.valueOf(row.text("action")),
        accountRef = row.text("accountRef"),
        instrumentRef = row.text("instrumentRef"),
        replacementInstrumentRef = row.optional("replacementInstrumentRef"),
        reason = readStatement(row.getValue("reason").jsonObject),
        counterArgument = readStatement(row.getValue("counterArgument").jsonObject),
        uncertainty = readStatement(row.getValue("uncertainty").jsonObject),
    )

    private fun readStatement(row: JsonObject) = EvidenceStatement(row.text("text"), row.ids("evidence"))

    private fun factSheet(archive: DigestArchive): JsonObject {
        val sheet = archive.facts
        return buildJsonObject {
            put("date", sheet.date.toString())
            put("capturedAt", sheet.capturedAt.toString())
            put("accounts", JsonArray(sheet.accounts.map { account ->
                buildJsonObject {
                    put("ref", account.ref)
                    put("type", account.type.name)
                    put("snapshotDate", account.snapshotDate.jsonOrNull())
                    put("takenAt", account.takenAt.jsonOrNull())
                    put("factIds", strings(account.factIds))
                    put("holdings", JsonArray(account.holdings.map(::holding)))
                    put("issues", strings(account.issues.map { it.name }.sorted()))
                }
            }))
            put("instruments", JsonArray(sheet.instruments.map { instrument ->
                buildJsonObject {
                    put("ref", instrument.ref)
                    put("code", instrument.code)
                    put("label", instrument.label)
                }
            }))
            put("facts", JsonArray(sheet.facts.map(::fact)))
            put("issues", strings(sheet.issues.map { it.name }.sorted()))
            put("marketGaps", JsonArray(sheet.marketGaps.map { gap ->
                buildJsonObject {
                    put("metric", gap.metric.name)
                    put("dimension", gap.dimension.jsonOrNull())
                    put("issue", gap.issue.name)
                }
            }))
            put("policyStatus", sheet.policyStatus?.name.jsonOrNull())
            put("commentaryAllowed", sheet.commentaryAllowed)
            sheet.corporate?.let { put("corporate", CorporateEvidenceJson.encode(it)) }
        }
    }

    private fun holding(value: DigestHolding): JsonObject = buildJsonObject {
        put("instrumentRef", value.instrumentRef.jsonOrNull())
        put("label", value.label)
        put("factIds", strings(value.factIds))
        value.displayValue?.let { put("displayValue", money(it)) }
        value.displayAccrued?.let { put("displayAccrued", money(it)) }
    }

    private fun money(value: Money) = buildJsonObject {
        put("amount", value.amount.toPlainString())
        put("currency", value.currency.code)
    }

    private fun fact(value: Fact): JsonObject = buildJsonObject {
        put("id", value.id)
        put("metric", value.metric.name)
        put("value", when (val typed = value.value) {
            is FactValue.Decimal -> buildJsonObject {
                put("type", "decimal")
                put("amount", typed.amount.toPlainString())
                put("unit", typed.unit.name)
                put("currency", typed.currency?.code.jsonOrNull())
            }
            is FactValue.Day -> buildJsonObject {
                put("type", "date")
                put("date", typed.date.toString())
            }
        })
        put("source", value.source.name)
        put("date", value.date.toString())
        put("observedAt", value.observedAt.jsonOrNull())
        put("fetchedAt", value.fetchedAt.jsonOrNull())
        put("priceBasis", value.priceBasis?.name.jsonOrNull())
        put("accountRef", value.accountRef.jsonOrNull())
        put("instrumentRef", value.instrumentRef.jsonOrNull())
        put("dimension", value.dimension.jsonOrNull())
        put("formula", value.formula.jsonOrNull())
        put("inputs", strings(value.inputs))
    }

    private fun commentary(value: Commentary): JsonObject = when (value) {
        is Commentary.Absent -> buildJsonObject { put("reason", value.reason.name) }
        is Commentary.Valid -> buildJsonObject {
            put("decision", buildJsonObject {
                put("noMaterialChange", value.value.noMaterialChange)
                put("headline", JsonArray(value.value.headline.map(::statement)))
                put("changes", JsonArray(value.value.changes.map(::statement)))
                put("watch", JsonArray(value.value.watch.map(::watchEntry)))
                put("review", JsonArray(value.value.review.map(::reviewEntry)))
            })
        }
    }

    private fun statement(value: EvidenceStatement): JsonObject = buildJsonObject {
        put("text", value.text)
        put("evidence", strings(value.evidence))
    }

    private fun watchEntry(value: WatchEntry): JsonObject = buildJsonObject {
        put("instrumentRef", value.instrumentRef)
        put("reason", statement(value.reason))
        put("counterArgument", statement(value.counterArgument))
        put("uncertainty", statement(value.uncertainty))
    }

    private fun reviewEntry(value: ReviewDecision): JsonObject = buildJsonObject {
        put("action", value.action.name)
        put("accountRef", value.accountRef)
        put("instrumentRef", value.instrumentRef)
        put("replacementInstrumentRef", value.replacementInstrumentRef.jsonOrNull())
        put("reason", statement(value.reason))
        put("counterArgument", statement(value.counterArgument))
        put("uncertainty", statement(value.uncertainty))
    }

    private fun strings(values: List<String>): JsonArray = buildJsonArray {
        values.forEach { add(JsonPrimitive(it)) }
    }

    private fun String?.jsonOrNull(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
    private fun java.time.Instant?.jsonOrNull(): JsonElement = this?.toString().jsonOrNull()
    private fun java.time.LocalDate?.jsonOrNull(): JsonElement = this?.toString().jsonOrNull()
}
