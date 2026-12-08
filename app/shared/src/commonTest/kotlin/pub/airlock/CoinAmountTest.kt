package pub.airlock

import kotlin.test.*
import pub.airlock.domain.*

class CoinAmountTest {
    @Test
    fun allRegisteredAssetsKeepTheirSmallestUnitInEveryLanguage() {
        val native = CoinCatalog.coins.map { it.coin to it.decimals }
        val tokens = Stablecoins.tokens.map { "${it.coin}:${it.symbol}" to it.decimals }
        assertEquals(104, native.size + tokens.size)
        for ((id, decimals) in native + tokens) {
            val unit = if (decimals == 0) "1" else "0." + "0".repeat(decimals - 1) + "1"
            for (language in listOf("pt", "en", "es", "fr", "it", "de", "ja", "zh")) {
                val rendered = CoinAmount.display(unit, decimals, language)
                assertEquals(DecimalInput.display(unit, language), rendered, "$id/$language")
                assertEquals("1", Amount.atomic(rendered.replace(',', '.'), decimals), id)
                assertEquals("0", CoinAmount.display("0", decimals, language), id)
            }
        }
    }

    @Test
    fun preservesLargeAndTinyAmountsWithoutFiatRounding() {
        assertEquals(
            "12345678901234567890,123456789012345678",
            CoinAmount.display("12345678901234567890.123456789012345678", 18, "pt"),
        )
        assertEquals("0,000000000000000001", CoinAmount.display("0.000000000000000001", 18, "pt"))
        assertEquals("12,34", CoinAmount.display("12.340000000000000000", 6, "pt"))
        assertEquals("42", CoinAmount.display("42.000000", 0, "en"))
        assertFailsWith<InputException> { CoinAmount.display("0.0000001", 6, "pt") }
        assertFailsWith<InputException> { CoinAmount.display("1e-18", 18, "en") }
    }

    @Test
    fun symbolDoesNotOverrideNetworkPrecision() {
        assertEquals(
            18,
            Stablecoins.tokens.single { it.coin == "bsc" && it.symbol == "USDC" }.decimals,
        )
        assertEquals(
            6,
            Stablecoins.tokens.single { it.coin == "polygon" && it.symbol == "USDC" }.decimals,
        )
        assertEquals(
            7,
            Stablecoins.tokens.single { it.coin == "stellar" && it.symbol == "USDC" }.decimals,
        )
        assertEquals(
            4,
            Stablecoins.tokens.single { it.coin == "solana" && it.symbol == "BRZ" }.decimals,
        )
        assertEquals(
            18,
            Stablecoins.tokens.single { it.coin == "polygon" && it.symbol == "BRLA" }.decimals,
        )
    }
}
