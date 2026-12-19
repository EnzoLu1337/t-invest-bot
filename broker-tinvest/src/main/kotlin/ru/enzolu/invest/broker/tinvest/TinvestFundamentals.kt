package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.CompanyFigures
import ru.enzolu.invest.domain.port.PublicShareFigures
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.ShareMetric
import ru.enzolu.invest.domain.port.ShareMetrics
import ru.enzolu.invest.domain.port.Ttm
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsRequest
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsResponse.StatisticResponse
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.ShareType

class TinvestFundamentals(channel: Channel) : FundamentalsSource, ShareMetrics, PublicShareFigures {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, AssetFigures> {
        if (uids.isEmpty()) return emptyMap()
        val stub = instruments.withDeadlineAfter(15, TimeUnit.SECONDS)
        val requested = uids.associateBy { it.value }
        val assets = stub.catalogue().filter { it.uid in requested }.associate { requested.getValue(it.uid) to it.assetUid }
        val results = stub.metrics(assets.values)
        return assets.mapNotNull { (uid, id) -> results[id]?.figures()?.let { uid to it } }.toMap()
    }

    override fun publicFigures(): List<CompanyFigures> {
        val stub = instruments.withDeadlineAfter(20, TimeUnit.SECONDS)
        val shares = stub.catalogue().filter { it.isin.isNotBlank() && it.ticker.isNotBlank() }
        require(shares.size in 1..500)
        val rows = stub.metrics(shares.map { it.assetUid })
        return shares.mapNotNull { share ->
            val figures = rows[share.assetUid]?.figures() ?: return@mapNotNull null
            CompanyFigures(InstrumentUid(share.uid), share.ticker, share.isin, figures)
        }
    }

    override fun screen(tickers: Set<String>): List<ShareMetric> {
        if (tickers.isEmpty()) return emptyList()
        val stub = instruments.withDeadlineAfter(20, TimeUnit.SECONDS)
        val shares = stub.catalogue().filter { it.ticker in tickers }.groupBy { it.ticker }.values
            .mapNotNull { it.singleOrNull() }.filter { it.buyAvailableFlag && it.isin.isNotBlank() && it.sector.isNotBlank() }
        val rows = stub.metrics(shares.map { it.assetUid })
        return shares.mapNotNull { share ->
            val row = rows[share.assetUid] ?: return@mapNotNull null
            val figures = row.figures() ?: return@mapNotNull null
            val pe = figures.pe?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
            if (figures.amounts[Ttm.PROFIT]?.isNegative() != false) return@mapNotNull null
            fun number(value: Double) = value.takeIf { it.isFinite() && it != 0.0 }?.toBigDecimal()
            ShareMetric(InstrumentUid(share.uid), share.ticker, share.isin, share.sector, share.forQualInvestorFlag,
                pe, number(row.roe), number(row.dividendYieldDailyTtm), number(row.netDebtToEbitda))
        }
    }

    private fun InstrumentsServiceGrpc.InstrumentsServiceBlockingStub.catalogue(): List<Share> {
        val request = InstrumentsRequest.newBuilder().setInstrumentStatus(InstrumentStatus.INSTRUMENT_STATUS_BASE).build()
        return shares(request).instrumentsList.groupBy { it.uid }.values.mapNotNull { it.singleOrNull() }.filter {
            it.uid.isNotBlank() && it.classCode == "TQBR" && it.currency.equals("rub", true) && it.assetUid.isNotBlank() &&
                it.shareType in setOf(ShareType.SHARE_TYPE_COMMON, ShareType.SHARE_TYPE_PREFERRED)
        }
    }

    private fun InstrumentsServiceGrpc.InstrumentsServiceBlockingStub.metrics(ids: Collection<String>): Map<String, StatisticResponse> {
        val results = mutableMapOf<String, StatisticResponse>()
        for (batch in ids.distinct().chunked(100)) {
            val query = GetAssetFundamentalsRequest.newBuilder().addAllAssets(batch).build()
            val rows = getAssetFundamentals(query).fundamentalsList.groupBy { it.assetUid }
            for (id in batch) rows[id]?.singleOrNull()?.let { results[id] = it }
        }
        return results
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
        val dividendYield = dividendYieldDailyTtm.takeIf { it.isFinite() && it != 0.0 }?.toBigDecimal()
        return AssetFigures(assetUid, amounts, pe, dividendYield)
    }
}
