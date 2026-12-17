package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.Ttm
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsRequest
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsResponse.StatisticResponse
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.ShareType

class TinvestFundamentals(channel: Channel) : FundamentalsSource {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, AssetFigures> {
        if (uids.isEmpty()) return emptyMap()
        val stub = instruments.withDeadlineAfter(15, TimeUnit.SECONDS)
        val request = InstrumentsRequest.newBuilder().setInstrumentStatus(InstrumentStatus.INSTRUMENT_STATUS_BASE).build()
        val requested = uids.associateBy { it.value }
        val assets = stub.shares(request).instrumentsList.filter { it.uid in requested }
            .groupBy { it.uid }.mapNotNull { (id, rows) ->
                val share = rows.singleOrNull() ?: return@mapNotNull null
                if (share.classCode != "TQBR" || !share.currency.equals("rub", true) || share.assetUid.isBlank() ||
                    share.shareType !in setOf(ShareType.SHARE_TYPE_COMMON, ShareType.SHARE_TYPE_PREFERRED)) return@mapNotNull null
                requested.getValue(id) to share.assetUid
            }.toMap()
        val results = mutableMapOf<String, AssetFigures>()
        for (batch in assets.values.distinct().chunked(100)) {
            val query = GetAssetFundamentalsRequest.newBuilder().addAllAssets(batch).build()
            val rows = stub.getAssetFundamentals(query).fundamentalsList.groupBy { it.assetUid }
            for (id in batch) rows[id]?.singleOrNull()?.figures()?.let { results[id] = it }
        }
        return assets.mapNotNull { (uid, id) -> results[id]?.let { uid to it } }.toMap()
    }

    private fun StatisticResponse.figures(): AssetFigures? {
        val code = try { CurrencyCode.of(currency) } catch (_: IllegalArgumentException) { return null }
        val amounts = buildMap {
            fun add(metric: Ttm, raw: Double) {
                if (!raw.isFinite() || raw == 0.0) return
                val value = Money(raw.toBigDecimal(), code)
                if (!value.isZero() && value.amount.precision() <= 24) put(metric, value)
            }
            if (revenueTtm > 0) add(Ttm.REVENUE, revenueTtm)
            add(Ttm.PROFIT, netIncomeTtm)
            add(Ttm.EBITDA, ebitdaTtm)
            add(Ttm.FCF, freeCashFlowTtm)
        }
        if (amounts.isEmpty()) return null
        val pe = peRatioTtm.takeIf { it.isFinite() && it != 0.0 }?.toBigDecimal()
        return AssetFigures(assetUid, amounts, pe)
    }
}
