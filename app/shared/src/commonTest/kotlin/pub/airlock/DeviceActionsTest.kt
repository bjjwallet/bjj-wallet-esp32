@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*
import pub.airlock.data.DemoHardwareWallet
import pub.airlock.data.MockWalletNetwork
import pub.airlock.data.VaultRepository
import pub.airlock.domain.*
import pub.airlock.presentation.*

class DeviceActionsTest {
    private class Events {
        var restarts = 0
        var disconnects = 0
        var controls = 0
    }

    private data class Fixture(
        val vm: WalletViewModel,
        val vault: VaultRepository,
        val storage: MemoryStorage,
        val hardware: HardwareWallet,
        val events: Events,
    )

    private suspend fun TestScope.withDevice(block: suspend TestScope.(Fixture) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val storage = MemoryStorage()
            val vault = VaultRepository(storage, TestCrypto(), dispatcher)
            vault.commitHardwareSynchronization(
                DemoHardwareWallet().synchronizeWallets(),
                vault.prepareAppSecurity("app123"),
                "Principal",
                "device",
            )
            vault.update {
                val first = it.savedWallets.single()
                val asset = it.assets.first()
                it.copy(
                    savedWallets = it.savedWallets + first.copy(id = "wallet-2", name = "Outra"),
                    theme = AppTheme.DARK,
                    language = "pt",
                    networkSettings = NetworkSettings(NetworkProvider.FREEDOM),
                    transfers = listOf(Transfer("tx", asset.id, "1", "public-destination")),
                    pendingSubmissions =
                        listOf(
                            PendingSubmission(
                                "pending",
                                "public-signed",
                                TransferQuote(asset, "public-destination", "1", "0.1"),
                                WalletMode.STANDARD,
                            )
                        ),
                )
            }
            val events = Events()
            val hardware =
                object : HardwareWallet by DemoHardwareWallet() {
                    override suspend fun disconnect() {
                        events.disconnects++
                    }

                    override suspend fun control(command: DeviceCommand) {
                        events.controls++
                    }
                }
            val vm =
                WalletViewModel(
                    vault,
                    hardware,
                    MockWalletNetwork(),
                    restartApp = { events.restarts++ },
                )
            advanceUntilIdle()
            vm.unlock("app123")
            advanceUntilIdle()
            vm.navigate(Screen.DEVICE)
            advanceUntilIdle()
            assertEquals(Screen.DEVICE, vm.state.value.screen)
            block(Fixture(vm, vault, storage, hardware, events))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun shutdownRequiresConfirmationAndCancellationKeepsAllData() = runTest {
        withDevice { (vm, vault, storage, _, events) ->
            val original = vault.snapshot()
            val originalBytes = storage.value
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            vm.requestDeviceCommand(DeviceCommand.SHUTDOWN)
            assertEquals(DeviceCommand.SHUTDOWN, vm.state.value.deviceCommandConfirmation)
            assertEquals(originalBytes, storage.value)
            vm.cancelDeviceCommand()
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            assertNull(vm.state.value.deviceCommandConfirmation)
            assertEquals(original, vault.snapshot())
            assertEquals(originalBytes, storage.value)
            assertEquals(0, events.restarts)
            assertEquals(0, events.disconnects)
            assertEquals(0, events.controls)
        }
    }

    @Test
    fun shutdownDeletesDurableDataAndReopensFirstConnectionWithoutHardwareCommands() = runTest {
        withDevice { (vm, vault, storage, hardware, events) ->
            vm.requestDeviceCommand(DeviceCommand.SHUTDOWN)
            vm.confirmDeviceCommand()
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            assertNull(storage.value)
            assertEquals(VaultSnapshot(), vault.snapshot())
            assertTrue(vm.state.value.savedWallets.isEmpty())
            assertTrue(vm.state.value.accounts.isEmpty())
            assertNull(vm.state.value.mode)
            assertEquals(1, events.restarts)
            assertEquals(1, events.disconnects)
            assertEquals(0, events.controls)
            val restored =
                VaultRepository(storage, TestCrypto(), StandardTestDispatcher(testScheduler))
            val reopened = WalletViewModel(restored, hardware, MockWalletNetwork())
            advanceUntilIdle()
            assertEquals(VaultSnapshot(), restored.snapshot())
            assertEquals(Screen.SYNC, reopened.state.value.screen)
        }
    }

    @Test
    fun rebootKeepsEverySavedFieldAndReopensAtLogin() = runTest {
        withDevice { (vm, vault, storage, hardware, events) ->
            val original = vault.snapshot()
            val originalBytes = storage.value
            vm.requestDeviceCommand(DeviceCommand.REBOOT)
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            assertEquals(originalBytes, storage.value)
            assertEquals(original, vault.snapshot())
            assertTrue(vm.state.value.accounts.isEmpty())
            assertNull(vm.state.value.mode)
            assertEquals(1, events.restarts)
            assertEquals(1, events.disconnects)
            assertEquals(0, events.controls)
            val restored =
                VaultRepository(storage, TestCrypto(), StandardTestDispatcher(testScheduler))
            val reopened = WalletViewModel(restored, hardware, MockWalletNetwork())
            advanceUntilIdle()
            assertEquals(Screen.LOGIN, reopened.state.value.screen)
            assertEquals(original, restored.snapshot())
        }
    }

    @Test
    fun failedDeletionKeepsDataAndAllowsExplicitRetry() = runTest {
        withDevice { (vm, vault, storage, _, events) ->
            val original = vault.snapshot()
            vm.requestDeviceCommand(DeviceCommand.SHUTDOWN)
            storage.failWrites = true
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            assertEquals(0, events.restarts)
            assertEquals(original, vault.snapshot())
            assertEquals(Screen.DEVICE, vm.state.value.screen)
            assertEquals(InputError.OPERATION_FAILED, vm.state.value.error)
            assertEquals(DeviceCommand.SHUTDOWN, vm.state.value.deviceCommandConfirmation)
            storage.failWrites = false
            vm.confirmDeviceCommand()
            advanceUntilIdle()
            assertNull(storage.value)
            assertEquals(1, events.restarts)
        }
    }

    @Test
    fun leavingDeviceScreenCancelsConfirmation() = runTest {
        withDevice { (vm, vault, _, _, events) ->
            val original = vault.snapshot()
            vm.requestDeviceCommand(DeviceCommand.SHUTDOWN)
            vm.navigate(Screen.ACCOUNTS)
            assertNull(vm.state.value.deviceCommandConfirmation)
            vm.confirmDeviceCommand()
            vm.requestDeviceCommand(DeviceCommand.SHUTDOWN)
            advanceUntilIdle()
            assertNull(vm.state.value.deviceCommandConfirmation)
            assertEquals(original, vault.snapshot())
            assertEquals(0, events.restarts)
        }
    }
}
