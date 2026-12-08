package pub.airlock.domain

/** Metal classification only after matching the pinned network, contract and precision. */
enum class PreciousMetal {
    GOLD,
    SILVER,
}

object PreciousMetals {
    internal val kinds =
        mapOf(
            "PAXG" to PreciousMetal.GOLD,
            "XAUT" to PreciousMetal.GOLD,
            "XAUt0" to PreciousMetal.GOLD,
            "KAU" to PreciousMetal.GOLD,
            "XAUM" to PreciousMetal.GOLD,
            "KAG" to PreciousMetal.SILVER,
            "XAGM" to PreciousMetal.SILVER,
            "SilverNZ" to PreciousMetal.SILVER,
        )

    val priceIds =
        mapOf(
            "PAXG" to "pax-gold",
            "XAUT" to "tether-gold",
            "XAUt0" to "tether-gold-tokens",
            "KAU" to "kinesis-gold",
            "KAG" to "kinesis-silver",
            "XAUM" to "matrixdock-gold",
            "XAGM" to "matrixdock-silver",
        )
    // SilverNZ has no verified market-price feed. Leave its USD valuation unknown.

    val tokens: List<TokenDefinition>
        get() = Stablecoins.tokens.filter { it.symbol in kinds }

    fun kind(asset: Asset): PreciousMetal? = Stablecoins.definition(asset)?.let { kinds[it.symbol] }

    fun kind(token: TokenDefinition): PreciousMetal? =
        if (token in Stablecoins.tokens) kinds[token.symbol] else null

    // A separate firmware capability prevents sending a new token to older fixed catalogs.
    fun supportedByHardware(asset: Asset) = kind(asset) != null
}
