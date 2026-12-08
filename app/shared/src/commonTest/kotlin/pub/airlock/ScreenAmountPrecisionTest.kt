package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import pub.airlock.data.VaultRepository
import pub.airlock.domain.*
import pub.airlock.ui.currencyBalance

class ScreenAmountPrecisionTest {
    private fun native(coin: CoinDefinition): Asset =
        Asset(
            coin.coin,
            coin.coin,
            coin.coin,
            coin.symbol,
            coin.name,
            "public-fixture",
            coin.icon,
            coin.decimals,
        )

    private fun assets(): List<Asset> =
        CoinCatalog.coins.map(::native) +
            Stablecoins.tokens.map { it.asset(native(CoinCatalog.get(it.coin))) }

    @Test
    fun accountAndCurrencyTotalsAcceptOnlyRedundantZeroPadding() {
        val all = assets()
        assertEquals(104, all.size)
        for (asset in all) {
            val unit = Amount.display("1", asset.decimals)
            val padded = if ('.' in unit) unit + "000" else "$unit.000"
            val copies =
                listOf(
                    asset.copy(balance = unit),
                    asset.copy(id = asset.id + ":second", balance = padded),
                )
            assertEquals("2", currencyBalance(copies), asset.id)
            assertEquals(padded, copies.last().balance, "Stored padding must remain untouched")
            val excess = "0." + "0".repeat(asset.decimals) + "1"
            assertFailsWith<InputException>(asset.id) {
                currencyBalance(listOf(asset.copy(balance = excess)))
            }
        }
    }

    @Test
    fun formattingAllScreenAmountsLeavesTheSavedVaultByteForByteUnchanged() = runTest {
        val storage = MemoryStorage()
        val vault = VaultRepository(storage, TestCrypto())
        val all =
            assets().map { asset ->
                val value =
                    "1" +
                        if (asset.decimals == 0) ""
                        else "." + "123456789".repeat(3).take(asset.decimals)
                asset.copy(
                    balance = value,
                    unlockedBalance = if (asset.coin == "monero") value else null,
                )
            }
        val brla = all.single { it.coin == "polygon" && it.symbol == "BRLA" }
        val hidden = brla.copy(id = "hidden-brla", accountId = "hidden-polygon")
        val quote =
            TransferQuote(
                brla,
                "fixture-destination",
                "0.000000000000000001",
                "0.000000000000000123",
            )
        vault.configureAppSecurity("fixture-app-pin")
        vault.update { snapshot ->
            snapshot.copy(
                accounts =
                    CoinCatalog.coins.map {
                        Account(it.coin, it.coin, it.name, it.symbol, it.icon, WalletMode.STANDARD)
                    } +
                        Account(
                            "hidden-polygon",
                            "polygon",
                            "Polygon",
                            "POL",
                            "",
                            WalletMode.HIDDEN,
                        ),
                assets = all + hidden,
                transfers =
                    listOf(
                        Transfer("fixture-history", brla.id, brla.balance, "fixture-peer", true)
                    ),
                pendingSubmissions =
                    listOf(
                        PendingSubmission(
                            "fixture-pending",
                            "fixture-signed-bytes",
                            quote,
                            WalletMode.STANDARD,
                        )
                    ),
                sourceDeviceId = "fixture-device",
            )
        }
        val before = vault.snapshot()
        val bytes = storage.value
        storage.failWrites = true
        for (asset in before.assets) for (language in AppLanguage.entries) {
            // Account/asset balances, address-source selector, unlocked/spendable balance.
            val display = CoinAmount.display(asset.balance, asset.decimals, language.code)
            assertEquals(
                Amount.atomic(asset.balance, asset.decimals),
                Amount.atomic(display.replace(',', '.'), asset.decimals),
            )
            CoinAmount.summary(
                Amount.display(currencyBalance(listOf(asset)), asset.decimals),
                asset,
                language.code,
            )
            asset.unlockedBalance?.let { CoinAmount.display(it, asset.decimals, language.code) }
            CoinAmount.display(
                TransferAmountPolicy.availableBalance(asset),
                asset.decimals,
                language.code,
            )
            // History, transfer entry mask/draft, confirmation amount, fee and native change.
            assertEquals(display, CoinAmount.history(asset.balance, language.code))
            assertEquals(
                Amount.atomic(asset.balance, asset.decimals),
                AtomicAmountInput.restore(display, asset.decimals),
            )
            val feeCurrency = CoinCatalog.get(asset.coin)
            val fee = Amount.display("1", feeCurrency.decimals)
            assertEquals(
                "1",
                Amount.atomic(
                    CoinAmount.display(fee, feeCurrency.decimals, language.code).replace(',', '.'),
                    feeCurrency.decimals,
                ),
            )
        }
        for (language in AppLanguage.entries) {
            CoinAmount.display(quote.amount, quote.asset.decimals, language.code)
            CoinAmount.display(quote.fee, quote.feeCurrency.decimals, language.code)
            CoinAmount.history("1e-81", language.code)
        }
        assertEquals(bytes, storage.value)
        assertEquals(before, VaultRepository(storage, TestCrypto()).snapshot())
        assertEquals(bytes, storage.value)
    }
}
