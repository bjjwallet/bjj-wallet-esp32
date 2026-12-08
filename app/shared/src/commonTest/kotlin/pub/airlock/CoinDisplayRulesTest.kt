package pub.airlock

import kotlin.test.*
import pub.airlock.domain.*

class CoinDisplayRulesTest {
    private fun native(coin: String): Asset {
        val def = CoinCatalog.get(coin)
        return Asset(
            coin,
            coin,
            coin,
            def.symbol,
            def.name,
            "public-fixture",
            def.icon,
            def.decimals,
        )
    }

    private fun token(coin: String, symbol: String) =
        Stablecoins.forNetwork(coin).single { it.symbol == symbol }.asset(native(coin))

    @Test
    fun allRegisteredAssetsUseTheirTransferPrecisionInEveryLanguage() {
        val assets =
            CoinCatalog.coins.map { native(it.coin) } +
                Stablecoins.tokens.map { it.asset(native(it.coin)) }
        assertEquals(104, assets.size)
        for (asset in assets) {
            val rule = CoinDisplayRules.forAsset(asset)
            assertEquals(asset.decimals, rule.maxDecimals, asset.id)
            val unit = Amount.display("1", asset.decimals)
            // Exercise every fractional place, beyond the former two/eight-place display limits.
            val fraction = "123456789".repeat(3).take(asset.decimals)
            val amount = "42" + if (fraction.isEmpty()) "" else ".$fraction"
            for (language in AppLanguage.entries) {
                assertEquals(
                    DecimalInput.display(unit, language.code),
                    CoinAmount.summary(unit, asset, language.code),
                    asset.id,
                )
                val rendered = CoinAmount.summary(amount, asset, language.code)
                assertEquals(DecimalInput.display(amount, language.code), rendered, asset.id)
                assertEquals(
                    Amount.atomic(amount, asset.decimals),
                    Amount.atomic(rendered.replace(',', '.'), asset.decimals),
                    asset.id,
                )
                assertFalse(rendered.contains('E') || rendered.contains('e'), asset.id)
                assertFalse(rendered.contains('≈') || rendered.contains('<'), asset.id)
            }
        }
    }

    @Test
    fun reportedBrlaBalanceStaysExactInListDetailsAndTransfers() {
        val asset = token("polygon", "BRLA").copy(balance = "5.3740923759023798")
        assertEquals("5,3740923759023798", CoinAmount.summary(asset.balance, asset, "pt"))
        assertEquals("5.3740923759023798", CoinAmount.summary(asset.balance, asset, "en"))
        assertEquals("5,3740923759023798", CoinAmount.display(asset.balance, asset.decimals, "pt"))
        assertEquals("5374092375902379800", Amount.atomic(asset.balance, asset.decimals))
        assertEquals(18, asset.decimals)
        assertEquals(
            "0,000000000000000001",
            CoinAmount.summary("0.000000000000000001", asset, "pt"),
        )
    }

    @Test
    fun rulesFollowTheNetworkAndContractRatherThanTheSymbol() {
        assertEquals(8, CoinDisplayRules.forAsset(native("bitcoin")).maxDecimals)
        assertEquals(9, CoinDisplayRules.forAsset(native("solana")).maxDecimals)
        assertEquals(12, CoinDisplayRules.forAsset(native("monero")).maxDecimals)
        assertEquals(18, CoinDisplayRules.forAsset(native("ethereum")).maxDecimals)
        assertEquals(6, CoinDisplayRules.forAsset(native("ripple")).maxDecimals)
        assertEquals(18, CoinDisplayRules.forAsset(token("bsc", "XRP")).maxDecimals)
        assertEquals(6, CoinDisplayRules.forAsset(token("solana", "XRP")).maxDecimals)
        assertEquals(0, CoinDisplayRules.forAsset(token("cardano", "SNEK")).maxDecimals)
        assertEquals(18, CoinDisplayRules.forAsset(token("bsc", "USDC")).maxDecimals)
        assertEquals(6, CoinDisplayRules.forAsset(token("polygon", "USDC")).maxDecimals)
        assertEquals(7, CoinDisplayRules.forAsset(token("stellar", "USDC")).maxDecimals)
        assertEquals(4, CoinDisplayRules.forAsset(token("solana", "BRZ")).maxDecimals)
        val usdc = token("polygon", "USDC")
        assertFailsWith<InputException> {
            CoinDisplayRules.forAsset(usdc.copy(contract = "unregistered"))
        }
        assertFailsWith<InputException> { CoinDisplayRules.forAsset(usdc.copy(decimals = 18)) }
        assertFailsWith<InputException> { CoinAmount.summary("0.0000001", usdc, "pt") }
    }

    @Test
    fun groupingAndLargeTinyAmountsNeverChangeTheQuantity() {
        val brla = token("polygon", "BRLA")
        assertEquals("0", CoinAmount.summary("0", brla, "pt"))
        assertEquals("5", CoinAmount.summary("5", brla, "pt"))
        assertEquals("0,01", CoinAmount.summary("0.01", brla, "pt"))
        assertEquals("0,009999999999999999", CoinAmount.summary("0.009999999999999999", brla, "pt"))
        assertEquals("5,375", CoinAmount.summary("5.375", brla, "pt"))
        assertEquals(
            "999,999999999999999999",
            CoinAmount.summary("999.999999999999999999", brla, "pt"),
        )
        val large = "12345678901234567890.125"
        assertEquals("12,345,678,901,234,567,890.125", CoinAmount.summary(large, brla, "en"))
        assertEquals("12.345.678.901.234.567.890,125", CoinAmount.summary(large, brla, "de"))
        assertEquals(
            "12\u202f345\u202f678\u202f901\u202f234\u202f567\u202f890,125",
            CoinAmount.summary(large, brla, "fr"),
        )
        assertEquals("1,234.00000001", CoinAmount.summary("1234.00000001", native("bitcoin"), "en"))
        assertEquals(
            "0.000000000000000001",
            CoinAmount.summary("0.000000000000000001", native("ethereum"), "en"),
        )
        assertEquals("0.000000000001", CoinAmount.summary("0.000000000001", native("monero"), "en"))
    }
}
