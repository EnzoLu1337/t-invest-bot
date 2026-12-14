package ru.enzolu.invest.domain.digest

import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.PolicyStatus

/** One short model statement tied to a bounded set of current facts. */
data class EvidenceStatement(val text: String, val evidence: List<String>)

data class WatchEntry(
    val instrumentRef: String,
    val reason: EvidenceStatement,
    val counterArgument: EvidenceStatement,
    val uncertainty: EvidenceStatement,
)

data class DecisionSet(
    val noMaterialChange: Boolean,
    val headline: List<EvidenceStatement>,
    val changes: List<EvidenceStatement>,
    val watch: List<WatchEntry>,
)

data class PolicyContext(
    val status: PolicyStatus,
    val allocation: Map<AssetClass, Band>,
    val maxDrawdownAlert: Ratio,
)

data class DecisionRequest(
    val facts: List<Fact>,
    val instrumentCodes: Map<String, String>,
    val policy: PolicyContext,
)

/** Fixed, non-sensitive reasons shared by the archive, diagnostics and bot. */
enum class NoCommentary {
    DISABLED, DATA_OR_POLICY, INPUT_TOO_LARGE, PROVIDER_FAILED, INVALID_RESPONSE,
    TIMEOUT, NETWORK_ERROR, RATE_LIMITED, SERVER_ERROR, HTTP_ERROR,
    RESPONSE_TOO_LARGE, INVALID_ENVELOPE, VALIDATION_FAILED,
}

sealed interface Commentary {
    data class Valid(val value: DecisionSet) : Commentary
    data class Absent(val reason: NoCommentary) : Commentary
}

const val DIGEST_PROMPT_VERSION = "digest-watch-v2"
