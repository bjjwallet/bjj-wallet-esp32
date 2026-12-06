package pub.airlock.domain

/** Localized quantities: exact detail/history values and exact, grouped list amounts. */
object CoinAmount {
    /** Exact list presentation, with the same precision as transfers. Never round or truncate. */
    fun summary(value: String, asset: Asset, language: String): String {
        val rule = CoinDisplayRules.forAsset(asset)
        return grouped(display(value, rule.maxDecimals, "en"), language)
    }

    private fun grouped(value: String, language: String): String {
        val separator =
            when (language) {
                "pt",
                "es",
                "it",
                "de" -> "."
                "fr" -> "\u202f"
                else -> ","
            }
        val whole =
            value.substringBefore('.').reversed().chunked(3).joinToString(separator).reversed()
        val fraction = value.substringAfter('.', "")
        return whole + if (fraction.isEmpty()) "" else DecimalInput.separator(language) + fraction
    }

    fun history(value: String, language: String): String =
        DecimalInput.display(LedgerAmount.decimal(value), language)

    fun display(value: String, decimals: Int, language: String): String {
        // Redundant trailing zeros do not increase the precision of an amount.
        val clean = if ('.' in value) value.trimEnd('0').removeSuffix(".") else value
        val canonical = Amount.display(Amount.atomic(clean, decimals), decimals)
        return DecimalInput.display(canonical, language)
    }
}
