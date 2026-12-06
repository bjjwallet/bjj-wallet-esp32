@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*
import pub.airlock.data.*
import pub.airlock.domain.*
import pub.airlock.presentation.*

class TransactionRefreshTest {
    @Test
    fun refreshRequestsEveryNetworkAndKeepsHistoryWhenBalancesFail() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (coin in CoinCatalog.coins.filter { it.coin !in setOf("monero", "ecash") }) {
                val native =
                    Asset(
                        coin.coin,
                        coin.coin,
                        coin.coin,
                        coin.symbol,
                        coin.name,
                        "public-address",
                        coin.icon,
                        coin.decimals,
                    )
                val asset =
                    if (coin.coin == "polygon")
                        Stablecoins.forNetwork("polygon")
                            .single { it.symbol == "BRLA" }
                            .asset(native)
                    else native
                val account =
                    Account(
                        coin.coin,
                        coin.coin,
                        coin.name,
                        coin.symbol,
                        coin.icon,
                        WalletMode.STANDARD,
                    )
                val storage = MemoryStorage()
                val vault = VaultRepository(storage, TestCrypto(), dispatcher)
                vault.update {
                    it.copy(
                        appSecurityConfigured = true,
                        accounts = listOf(account),
                        assets = listOf(native, asset).distinctBy { it.id },
                    )
                }
                var reads = 0
                var failHistory = false
                val network =
                    object : WalletNetwork {
                        override suspend fun prices(symbols: List<String>): Map<String, String> =
                            throw InputException(InputError.PROVIDER_UNAVAILABLE)

                        override suspend fun balance(asset: Asset): String =
                            throw InputException(InputError.PROVIDER_UNAVAILABLE)

                        override suspend fun estimate(
                            asset: Asset,
                            destination: String,
                            amount: String,
                        ): TransferQuote = error("unused")

                        override suspend fun broadcast(signedTransaction: String): String =
                            error("unused")

                        override suspend fun transactionHistory(
                            asset: Asset,
                            cursor: String?,
                        ): TransactionPage {
                            reads++
                            if (failHistory) throw InputException(InputError.PROVIDER_UNAVAILABLE)
                            return TransactionPage(
                                listOf(
                                    Transfer(
                                        "tx-${cursor ?: "first"}",
                                        asset.id,
                                        Amount.display("1", asset.decimals),
                                        "public-sender",
                                        true,
                                        TransferStatus.CONFIRMED,
                                    )
                                ),
                                if (cursor == null) "older" else null,
                            )
                        }
                    }
                val hardware =
                    object : HardwareWallet by DemoHardwareWallet() {
                        override val simulated = false
                    }
                val vm = WalletViewModel(vault, hardware, network)
                advanceUntilIdle()
                vm.open(vm.state.value.assets.single { it.id == asset.id })
                vm.showTransactions()
                advanceUntilIdle()
                assertEquals(1, reads, coin.coin)
                assertEquals(
                    1,
                    vm.state.value.chainHistory.getValue(asset.id).transfers.size,
                    coin.coin,
                )
                vm.loadMoreTransactions()
                advanceUntilIdle()
                assertEquals(
                    2,
                    vm.state.value.chainHistory.getValue(asset.id).transfers.size,
                    coin.coin,
                )
                failHistory = true
                vm.refreshTransactions()
                advanceUntilIdle()
                assertEquals(
                    2,
                    vm.state.value.chainHistory.getValue(asset.id).transfers.size,
                    "Cached history: ${coin.coin}",
                )
                assertEquals(
                    InputError.PROVIDER_UNAVAILABLE,
                    vm.state.value.historyErrors[asset.id],
                    coin.coin,
                )
                assertFalse(vm.state.value.refreshingTransactions)
                assertEquals(
                    2,
                    vault.snapshot().transfers.size,
                    "Verified history is cached durably without dropping older pages",
                )
                vm.lock()
                advanceUntilIdle()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
