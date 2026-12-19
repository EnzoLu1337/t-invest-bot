package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.Channel
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.ConsensusForecast
import ru.enzolu.invest.domain.port.ConsensusSource
import ru.enzolu.invest.domain.time.MOSCOW
import ru.tinkoff.piapi.contract.v1.GetConsensusForecastsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.Page

/** Read-only T-Invest consensus feed. Invalid or ambiguous rows are discarded. */
class TinvestConsensus(channel: Channel) : ConsensusSource {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, ConsensusForecast> {
        if (uids.isEmpty()) return emptyMap()
        val requested = uids.associateBy { it.value }
        val rows = mutableListOf<ConsensusForecast>()
        val stub = instruments.withDeadlineAfter(20, TimeUnit.SECONDS)
        var pageNumber = 0
        while (true) {
            val response = stub.getConsensusForecasts(
                GetConsensusForecastsRequest.newBuilder()
                    .setPaging(Page.newBuilder().setPageNumber(pageNumber).setLimit(PAGE_SIZE))
                    .build(),
            )
            response.itemsList.mapNotNullTo(rows) { it.toDomain(requested) }
            if (response.itemsCount < PAGE_SIZE || requested.keys.all { uid -> rows.any { it.uid.value == uid } }) break
            require(++pageNumber < MAX_PAGES) { "Consensus pagination exceeded bound" }
        }
        return rows.filter { it.uid in uids }.groupBy { it.uid }.mapNotNull { (uid, values) ->
            values.maxByOrNull { it.createdAt }?.let { uid to it }
        }.toMap()
    }

    private fun ru.tinkoff.piapi.contract.v1.GetConsensusForecastsResponse.ConsensusForecastsItem.toDomain(
        requested: Map<String, InstrumentUid>,
    ): ConsensusForecast? {
        val uid = requested[this.uid] ?: return null
        val created = createdAt.takeIf { hasCreatedAt() }?.safeInstant() ?: return null
        val prognosis = prognosisDate.takeIf { hasPrognosisDate() }?.safeInstant()?.atZone(MOSCOW)?.toLocalDate() ?: return null
        val currency = runCatching { CurrencyCode.of(currency) }.getOrNull() ?: return null
        val target = bestTargetPrice.takeIf { hasBestTargetPrice() }?.toDecimal()?.canonical()?.takeIf { it.signum() > 0 }
        val low = bestTargetLow.takeIf { hasBestTargetLow() }?.toDecimal()?.canonical()?.takeIf { it.signum() > 0 }
        val high = bestTargetHigh.takeIf { hasBestTargetHigh() }?.toDecimal()?.canonical()?.takeIf { it.signum() > 0 }
        return runCatching {
            ConsensusForecast(uid, created, prognosis, currency, target, low, high,
                totalBuyRecommend, totalHoldRecommend, totalSellRecommend, consensusValue)
        }.getOrNull()
    }

    private fun Timestamp.safeInstant() = runCatching {
        require(seconds >= 0 && nanos in 0..999_999_999)
        java.time.Instant.ofEpochSecond(seconds, nanos.toLong())
    }.getOrNull()

    private companion object {
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 100
    }
}
