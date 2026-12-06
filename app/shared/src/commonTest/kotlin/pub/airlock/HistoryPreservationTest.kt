package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import pub.airlock.data.*
import pub.airlock.domain.*

class HistoryPreservationTest {
    @Test
    fun exponentAmountsAndSignedLedgerDeltasStayExact() {
        assertEquals("0." + "0".repeat(80) + "1", LedgerAmount.decimal("1e-81"))
        assertEquals("9007199254740993", LedgerAmount.decimal("9.007199254740993e15"))
        assertEquals(
            "0.000000000000000001",
            LedgerAmount.difference("9007199254740993", "9007199254740993.000000000000000001")
                ?.first,
        )
        assertEquals("0", LedgerAmount.sum(listOf("9007199254740993", "-9007199254740993")))
        assertEquals("0,00000000000000000001", CoinAmount.history("1e-20", "pt"))
        listOf("NaN", "Infinity", "1.2.3", "1e999", "1e-101").forEach {
            assertFailsWith<InputException> { LedgerAmount.decimal(it) }
        }
    }

    @Test
    fun partialPagesDoNotDeleteEventsAndFailedWritesLeaveDurableBytesUnchanged() = runTest {
        val storage = MemoryStorage()
        val vault = VaultRepository(storage, TestCrypto())
        val native =
            Asset(
                "native",
                "standard",
                "polygon",
                "POL",
                "Polygon",
                "0x" + "1".repeat(40),
                "",
                18,
                balance = "2",
            )
        val hidden = native.copy(id = "hidden", accountId = "hidden-account", balance = "7")
        val account =
            Account(
                "standard",
                "polygon",
                "Polygon",
                "POL",
                "",
                WalletMode.STANDARD,
                nextReceiveIndex = 12,
            )
        val hiddenAccount = account.copy(id = "hidden-account", mode = WalletMode.HIDDEN)
        val review = Transfer("0x" + "a".repeat(64), native.id, "1", "reviewed-destination")
        val hiddenTx = Transfer("hidden-tx", hidden.id, "3", "hidden-destination", true)
        vault.configureAppSecurity("fixture-pin")
        vault.update {
            it.copy(
                accounts = listOf(account, hiddenAccount),
                assets = listOf(native, hidden),
                transfers = listOf(review, hiddenTx),
                language = "pt",
                theme = AppTheme.DARK,
                sourceDeviceId = "fixture-device",
            )
        }
        val before = vault.snapshot()
        val walletId = before.activeWalletId
        val first =
            Transfer(
                "0x" + "a".repeat(64) + ":1",
                native.id,
                "0.5",
                "sender",
                true,
                TransferStatus.CONFIRMED,
            )
        val second = first.copy(id = "0x" + "a".repeat(64) + ":2", amount = "0.25")
        vault.cacheHistory(walletId, native.id, listOf(first))
        vault.cacheHistory(walletId, native.id, listOf(second))
        vault.cacheHistory(walletId, native.id, listOf(second))
        val loaded = VaultRepository(storage, TestCrypto()).snapshot()
        assertEquals(setOf(review, hiddenTx, first, second), loaded.transfers.toSet())
        assertEquals(before.assets, loaded.assets)
        assertEquals(before.accounts, loaded.accounts)
        assertEquals(before.appPin, loaded.appPin)
        assertEquals(before.language, loaded.language)
        assertEquals(before.theme, loaded.theme)
        assertEquals(before.sourceDeviceId, loaded.sourceDeviceId)
        assertEquals(
            3,
            TransferHistory.merge(loaded.transfers.filter { it.assetId == native.id }, emptyList())
                .size,
        )
        val bytes = storage.value
        storage.failWrites = true
        assertFails { vault.cacheHistory(walletId, native.id, listOf(second.copy(id = "another"))) }
        assertEquals(bytes, storage.value)
        storage.failWrites = false
        assertEquals(loaded, VaultRepository(storage, TestCrypto()).snapshot())
        assertTrue(VaultRepository(storage, TestCrypto()).unlockApp("fixture-pin"))
    }

    @Test
    fun canonicalEventsReplaceLegacyIndexRowsOnlyInTheDisplay() {
        val hash = "0x" + "a".repeat(64)
        val legacy = Transfer("$hash:asset:0", "asset", "1.2", "sender", true)
        val exact = legacy.copy(id = "$hash:17", amount = "1.234567890123456789")
        val stored = TransferHistory.cache(listOf(legacy), listOf(exact))
        assertEquals(2, stored.size)
        assertEquals(listOf(exact), TransferHistory.merge(stored, emptyList()))
    }

    @Test
    fun base58TransactionIdsRetainTheirCaseAndIdentity() {
        val first = Transfer("G" + "2".repeat(86), "sol", "1", "peer", true)
        val second = first.copy(id = "g" + "2".repeat(86))
        assertEquals(2, TransferHistory.cache(listOf(first), listOf(second)).size)
        assertEquals(2, TransferHistory.merge(listOf(first), listOf(second)).size)
    }

    @Test
    fun moneroKeepsEveryVerifiedTransferAcrossFurtherScansAndRestart() = runTest {
        val storage = MemoryStorage()
        val vault = VaultRepository(storage, TestCrypto())
        val watch =
            MoneroWatchWallet(
                "4AdUndXHHZ6cfufTMvppY6JwXNouMBzSkbLYfpAV5Usx3skxNgYeYTRj5UzqtReoS44qo9mtmXCqY45DJ852K5Jv2684Rge",
                "01" + "00".repeat(31),
                10,
                emptyList(),
            )
        vault.saveMoneroWatchWallet(WalletMode.STANDARD, watch)
        val first = MoneroTransfer("1".repeat(64), "0.000000000001", true)
        val second = MoneroTransfer("2".repeat(64), "1.234567890123", true)
        vault.refreshMonero(WalletMode.STANDARD) {
            MoneroScan("2", 11, null, "2", listOf(first, second))
        }
        val third = MoneroTransfer("3".repeat(64), "0.5", false)
        vault.refreshMonero(WalletMode.STANDARD) {
            MoneroScan("1.5", 12, third, "1.5", listOf(third))
        }
        val loaded = VaultRepository(storage, TestCrypto()).snapshot()
        assertEquals(
            setOf(first.txId, second.txId, third.txId),
            loaded.transfers.map { it.id }.toSet(),
        )
        assertEquals(first.amount, loaded.transfers.single { it.id == first.txId }.amount)
        assertEquals(watch, loaded.moneroWatchWallets[WalletMode.STANDARD])
        assertEquals(12L, loaded.moneroScanHeights[WalletMode.STANDARD])
    }
}
