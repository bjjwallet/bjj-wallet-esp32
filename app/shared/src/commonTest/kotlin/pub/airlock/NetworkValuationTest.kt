package pub.airlock

import kotlin.test.*
import pub.airlock.domain.*
import pub.airlock.presentation.WalletUiState
import pub.airlock.ui.networkUsd

class NetworkValuationTest {
    private val polygon =
        Account("polygon-account", "polygon", "Polygon", "POL", "pol.svg", WalletMode.STANDARD)

    private fun native(account: Account, balance: String): Asset {
        val coin = CoinCatalog.get(account.coin)
        return Asset(
            "${account.id}:native",
            account.id,
            account.coin,
            coin.symbol,
            coin.name,
            "public-fixture",
            coin.icon,
            coin.decimals,
            balance,
        )
    }

    private fun token(symbol: String, balance: String): Asset =
        Stablecoins.forNetwork("polygon")
            .single { it.symbol == symbol }
            .asset(native(polygon, "0"))
            .copy(balance = balance)

    @Test
    fun networkTotalIncludesNativeTokensAndEveryAddressWithoutOtherAccounts() {
        val pol = native(polygon, "2")
        val usdc = token("USDC", "10.5")
        val brla = token("BRLA", "5")
        val otherAddress =
            usdc.copy(id = "second-address", address = "other-public-fixture", balance = "3.25")
        val otherAccount =
            brla.copy(id = "other-account", accountId = "other-polygon", balance = "999")
        val bitcoin =
            native(
                Account("bitcoin", "bitcoin", "Bitcoin", "BTC", "btc.svg", WalletMode.STANDARD),
                "1",
            )
        val state =
            WalletUiState(
                assets = listOf(pol, usdc, brla, otherAddress, otherAccount, bitcoin),
                selectedAccount = polygon,
                selectedAsset = brla,
                prices = mapOf("POL" to "0.25", "USDC" to "1", "BRLA" to "0.2", "BTC" to "100000"),
            )

        assertEquals("15.25", state.networkUsd(polygon))
        assertEquals("15.25", state.copy(selectedAsset = pol).networkUsd(polygon))
    }

    @Test
    fun tokensStillContributeWhenTheNativeCoinBalanceIsZero() {
        val state =
            WalletUiState(
                assets = listOf(native(polygon, "0"), token("BRLA", "5.3740923759023798")),
                prices = mapOf("POL" to "0.25", "BRLA" to "0.2"),
            )

        assertEquals("1.07", state.networkUsd(polygon))
        assertEquals("5.3740923759023798", state.assets.last().balance)
    }

    @Test
    fun missingTokenPricesDoNotProduceAnIncompleteNetworkTotal() {
        val state =
            WalletUiState(
                assets = listOf(native(polygon, "2"), token("BRLA", "5")),
                prices = mapOf("POL" to "0.25"),
            )

        assertEquals("—", state.networkUsd(polygon))
    }

    @Test
    fun pendingPublicDataDoesNotShowACachedTotalAsComplete() {
        val state =
            WalletUiState(
                assets = listOf(native(polygon, "2"), token("BRLA", "5")),
                prices = mapOf("POL" to "0.25", "BRLA" to "0.2"),
            )

        assertEquals("—", state.networkUsd(polygon.copy(pendingPublicData = true)))
    }
}
