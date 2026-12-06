package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import pub.airlock.data.VaultRepository
import pub.airlock.data.network.EvmEncoding
import pub.airlock.domain.*

class BrlaPolygonTest {
    private val contract = "0xe6a537a407488807f0bbeb0038b79004f19dddfb"
    private val token
        get() = Stablecoins.forNetwork("polygon").single { it.symbol == "BRLA" }

    private fun native(id: String, mode: WalletMode) =
        Asset(
            "$id:${mode.name}:polygon:0",
            "$id:${mode.name}:polygon",
            "polygon",
            "POL",
            "Polygon",
            "0x9858EfFD232B4033E47d90003D41EC34EcaEda94",
            "pol.svg",
            18,
            "2.5",
            derivationPath = "m/44'/60'/0'/0/0",
        )

    private fun oldWallet(id: String): SavedWallet {
        val natives = WalletMode.entries.map { native(id, it) }
        val assets =
            natives.flatMap { source ->
                listOf(source) +
                    Stablecoins.forNetwork("polygon")
                        .filterNot { it.symbol == "BRLA" }
                        .map { it.asset(source).copy(balance = "12.3456") }
            }
        val payment = assets.first { it.symbol == "BRZ" }
        return SavedWallet(
            id,
            "Carteira $id",
            accounts =
                WalletMode.entries.map { mode ->
                    val source = native(id, mode)
                    Account(
                        source.accountId,
                        "polygon",
                        "Polygon",
                        "POL",
                        "pol.svg",
                        mode,
                        xpub = "public-key-$id",
                        path = source.derivationPath,
                        nextReceiveIndex = 7,
                    )
                },
            assets = assets,
            transfers = listOf(Transfer("old-tx-$id", payment.id, "1", "public-recipient")),
            pendingSubmissions =
                listOf(
                    PendingSubmission(
                        "pending-$id",
                        "public-signed-bytes",
                        TransferQuote(payment, "public-recipient", "1", "0.0001"),
                        WalletMode.STANDARD,
                    )
                ),
            sourceDeviceId = "device-$id",
        )
    }

    @Test
    fun brlaUsesThePolygonContractAndExactPrecisionWithFeesInPol() {
        val source = native("first", WalletMode.STANDARD)
        val brla = token.asset(source).copy(balance = "1.25")
        assertEquals(contract, token.contract)
        assertEquals(18, brla.decimals)
        assertEquals(source.address, brla.address)
        assertEquals(source.derivationPath, brla.derivationPath)
        assertEquals("1", Amount.atomic("0.000000000000000001", 18))
        val quote =
            TransferQuote(brla, "0x1111111111111111111111111111111111111111", "1.25", "0.0001")
        val remaining = TransferAccounting.remaining(quote, listOf(source, brla))
        assertEquals("0", remaining[brla.id])
        assertEquals("2.4999", remaining[source.id])
        assertEquals("POL", quote.feeCurrency.symbol)
        val encoded = EvmEncoding.payment(brla, quote.destination, quote.amount)
        assertEquals(contract, encoded.first)
        assertEquals("0x0", encoded.second)
        assertTrue(encoded.third.startsWith("0xa9059cbb"))
        for (invalid in
            listOf(brla.copy(contract = "0x" + "1".repeat(40)), brla.copy(coin = "ethereum"))) {
            assertFalse(EvmNetworks.supportsPayment(invalid))
            assertFailsWith<InputException> {
                TransferAccounting.remaining(quote.copy(asset = invalid), listOf(source, invalid))
            }
        }
        assertFailsWith<InputException> { Amount.atomic("0.0000000000000000001", 18) }
    }

    @Test
    fun existingWalletsGainBrlaOnceWithoutChangingTheirDataOrGlobalSettings() = runTest {
        val storage = MemoryStorage()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vault = VaultRepository(storage, TestCrypto(), dispatcher)
        val first = oldWallet("first")
        val second = oldWallet("second")
        val security = vault.prepareAppSecurity("app123")
        vault.update {
            first.activate(
                VaultSnapshot(
                    activeWalletId = first.id,
                    savedWallets = listOf(first, second),
                    appSecurityConfigured = true,
                    appPin = security.pin,
                    hardwarePinFailures = 2,
                    hardwareBlockedUntil = 1234,
                    language = "pt",
                    theme = AppTheme.DARK,
                    networkSettings =
                        NetworkSettings(NetworkProvider.MORALIS, moralisKey = "public-test-key"),
                )
            )
        }
        suspend fun migrateAndCheck() {
            val before = vault.snapshot()
            repeat(2) { for (mode in WalletMode.entries) vault.registerStablecoins(mode) }
            val after = vault.snapshot()
            assertEquals(2, after.assets.count { it.symbol == "BRLA" })
            assertEquals(before.assets, after.assets.filterNot { it.symbol == "BRLA" })
            assertTrue(
                after.assets
                    .filter { it.symbol == "BRLA" }
                    .all { it.contract == contract && it.balance == "0" && it.decimals == 18 }
            )
            assertEquals(
                before.copy(assets = after.assets, savedWallets = after.savedWallets),
                after,
            )
            for (saved in before.savedWallets) {
                val updated = after.savedWallets.single { it.id == saved.id }
                assertEquals(saved.copy(assets = updated.assets), updated)
                if (saved.id != before.activeWalletId) assertEquals(saved, updated)
            }
        }
        migrateAndCheck()
        vault.selectWallet(second.id)
        migrateAndCheck()
        assertEquals(
            vault.snapshot(),
            VaultRepository(storage, TestCrypto(), dispatcher).snapshot(),
        )
        assertTrue(vault.unlockApp("app123"))
    }

    @Test
    fun failedBrlaRegistrationLeavesTheExistingVaultIntact() = runTest {
        val storage = MemoryStorage()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vault = VaultRepository(storage, TestCrypto(), dispatcher)
        val first = oldWallet("first")
        vault.update {
            first.activate(VaultSnapshot(activeWalletId = first.id, savedWallets = listOf(first)))
        }
        val before = vault.snapshot()
        val bytes = storage.value
        storage.failWrites = true
        assertFailsWith<IllegalStateException> { vault.registerStablecoins(WalletMode.STANDARD) }
        storage.failWrites = false
        assertEquals(bytes, storage.value)
        assertEquals(before, vault.snapshot())
        assertEquals(before, VaultRepository(storage, TestCrypto(), dispatcher).snapshot())
    }
}
