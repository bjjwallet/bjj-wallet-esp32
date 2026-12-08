package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import pub.airlock.data.VaultRepository
import pub.airlock.domain.*

class MoneroNetworkIsolationTest {
    // Public fixtures only; the scalar is not a user credential.
    private val mainAddress =
        "4AdUndXHHZ6cfufTMvppY6JwXNouMBzSkbLYfpAV5Usx3skxNgYeYTRj5UzqtReoS44qo9mtmXCqY45DJ852K5Jv2684Rge"
    private val stageAddress =
        "5Aur6tRd1TTFK3wYL2hLWQFGt87ZTeRkufS6JoQZu6MEFDokAQeGWmu9MA3GFq1yVLSJQbKJqVAn9F9DLYGpRzRAETHfXkW"

    private fun watch(network: MoneroNetwork) =
        MoneroWatchWallet(
            if (network == MoneroNetwork.MAINNET) mainAddress else stageAddress,
            "01" + "00".repeat(31),
            10,
            emptyList(),
            network,
        )

    @Test
    fun legacyStagenetAndMainnetRemainSeparateAcrossRestartAndWalletModes() = runTest {
        for (mode in WalletMode.entries) {
            val storage = MemoryStorage()
            var vault = VaultRepository(storage, TestCrypto())
            vault.enableAccount(mode, "monero")
            vault.saveMoneroWatchWallet(mode, watch(MoneroNetwork.STAGENET))
            vault.refreshMonero(mode) {
                MoneroScan(
                    "1.000000000001",
                    42,
                    MoneroTransfer("a".repeat(64), "0.000000000001", true),
                    "1",
                )
            }
            val legacy = vault.snapshot()
            val asset = legacy.assets.single()
            val pending =
                PendingSubmission(
                    "b".repeat(64),
                    "0123",
                    TransferQuote(asset, stageAddress, "0.000000000001", "0.000000000001"),
                    mode,
                )
            vault.update {
                it.copy(
                    pendingSubmissions = listOf(pending),
                    language = "pt",
                    hardwarePinFailures = 2,
                )
            }
            // Mimic the old schema, which has no explicit network selection/archive fields.
            val encoded = Json.parseToJsonElement(storage.value!!).jsonObject
            storage.value = JsonObject(encoded - "moneroNetworks" - "moneroArchives").toString()
            vault = VaultRepository(storage, TestCrypto())
            val walletId = vault.snapshot().activeWalletId!!
            assertEquals(MoneroNetwork.STAGENET, vault.snapshot().moneroNetwork(mode))
            vault.selectMoneroNetwork(mode, walletId, MoneroNetwork.MAINNET)
            val main = vault.snapshot()
            assertTrue(main.assets.isEmpty())
            assertTrue(main.transfers.isEmpty())
            assertTrue(main.pendingSubmissions.isEmpty())
            assertNull(main.moneroWatchWallets[mode])
            assertNull(main.moneroScanHeights[mode])
            assertEquals("pt", main.language)
            assertEquals(2, main.hardwarePinFailures)
            assertEquals(
                pending,
                main.moneroArchives
                    .getValue(mode)
                    .getValue(MoneroNetwork.STAGENET)
                    .pendingSubmissions
                    .single(),
            )
            vault.saveMoneroWatchWallet(mode, watch(MoneroNetwork.MAINNET), walletId)
            vault.refreshMonero(mode) { MoneroScan("2.000000000001", 75, null, "2") }
            vault = VaultRepository(storage, TestCrypto())
            vault.selectMoneroNetwork(mode, walletId, MoneroNetwork.STAGENET)
            val restored = vault.snapshot()
            assertEquals(legacy.assets, restored.assets)
            assertEquals(legacy.transfers, restored.transfers)
            assertEquals(legacy.moneroWatchWallets, restored.moneroWatchWallets)
            assertEquals(42L, restored.moneroScanHeights[mode])
            assertEquals(listOf(pending), restored.pendingSubmissions)
            assertNull(restored.moneroNetworks[WalletMode.entries.single { it != mode }])
            vault.update {
                it.copy(
                    savedWallets = it.savedWallets + SavedWallet("other", "Other public fixture")
                )
            }
            vault.selectWallet("other")
            assertTrue(vault.snapshot().moneroArchives.isEmpty())
            assertTrue(vault.snapshot().moneroNetworks.isEmpty())
            vault.selectWallet(walletId)
            vault.selectMoneroNetwork(mode, walletId, MoneroNetwork.MAINNET)
            assertEquals("2.000000000001", vault.snapshot().assets.single().balance)
            assertEquals(75L, vault.snapshot().moneroScanHeights[mode])
            assertTrue(vault.snapshot().pendingSubmissions.isEmpty())
        }
    }

    @Test
    fun aWrongNetworkExportCannotOverwriteTheSelectedNetwork() = runTest {
        val vault = VaultRepository(MemoryStorage(), TestCrypto())
        vault.enableAccount(WalletMode.STANDARD, "monero")
        val id = vault.snapshot().activeWalletId!!
        vault.selectMoneroNetwork(WalletMode.STANDARD, id, MoneroNetwork.MAINNET)
        val before = vault.snapshot()
        assertFailsWith<InputException> {
            vault.saveMoneroWatchWallet(WalletMode.STANDARD, watch(MoneroNetwork.STAGENET), id)
        }
        assertFailsWith<InputException> {
            vault.saveMoneroReceiveAddress(
                WalletMode.STANDARD,
                MoneroReceiveAddress(stageAddress, MoneroNetwork.STAGENET),
                id,
            )
        }
        assertEquals(before, vault.snapshot())
        assertEquals(MoneroNetwork.MAINNET, VaultSnapshot().moneroNetwork(WalletMode.STANDARD))
    }
}
