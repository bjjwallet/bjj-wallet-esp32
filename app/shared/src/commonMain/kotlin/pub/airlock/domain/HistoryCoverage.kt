package pub.airlock.domain

/** Registration coverage, including Monero's local, verified watch-only scanner. */
object HistoryCoverage {
    fun supports(asset: Asset): Boolean {
        val coin = CoinCatalog.find(asset.coin) ?: return false
        return if (asset.contract.isEmpty())
            asset.symbol == coin.symbol && asset.decimals == coin.decimals
        else Stablecoins.definition(asset) != null
    }
}
