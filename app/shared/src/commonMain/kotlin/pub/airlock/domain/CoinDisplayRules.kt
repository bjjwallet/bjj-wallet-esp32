package pub.airlock.domain

/** The list uses the same precision as the asset's transfer definition. */
data class CoinDisplayRule(val maxDecimals: Int)

/** One source of truth per network and contract; no separate visual rounding policy. */
object CoinDisplayRules {
    fun forAsset(asset: Asset): CoinDisplayRule {
        val decimals =
            if (asset.contract.isEmpty()) {
                val coin =
                    CoinCatalog.find(asset.coin)
                        ?: throw InputException(InputError.NETWORK_UNSUPPORTED)
                requireInput(asset.symbol == coin.symbol, InputError.NETWORK_UNSUPPORTED)
                coin.decimals
            } else {
                Stablecoins.definition(asset)?.decimals
                    ?: throw InputException(InputError.NETWORK_UNSUPPORTED)
            }
        requireInput(asset.decimals == decimals, InputError.NETWORK_UNSUPPORTED)
        return CoinDisplayRule(decimals)
    }
}
