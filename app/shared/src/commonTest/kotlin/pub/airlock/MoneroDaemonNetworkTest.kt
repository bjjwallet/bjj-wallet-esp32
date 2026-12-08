@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package pub.airlock

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.HttpTimeout
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*
import pub.airlock.data.monero.LocalMoneroScanner
import pub.airlock.domain.*

class MoneroDaemonNetworkTest {
    @Test
    fun broadcastAndRetryQueriesUseTheExplicitTransactionNetwork() = runTest {
        for (network in MoneroNetwork.entries) {
            val paths = mutableListOf<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        assertEquals(
                            if (network == MoneroNetwork.MAINNET) 18081 else 38089,
                            request.url.port,
                        )
                        paths += request.url.encodedPath
                        respond(
                            when (request.url.encodedPath) {
                                "/get_info" -> """{"status":"OK","nettype":"${network.wireName}"}"""
                                "/get_transactions" -> """{"txs":[]}"""
                                "/send_raw_transaction" -> """{"status":"OK","not_relayed":false}"""
                                else -> error("Unexpected RPC method")
                            }
                        )
                    }
                ) {
                    install(HttpTimeout)
                }
            val scanner = LocalMoneroScanner(client, { error("No runtime needed for relay") })
            try {
                assertEquals(
                    TransferStatus.SUBMITTED,
                    scanner.submitTransfer(network, "a".repeat(64), "0123"),
                )
                assertEquals(
                    listOf("/get_info", "/get_transactions", "/send_raw_transaction"),
                    paths,
                )
            } finally {
                scanner.clear()
                client.close()
            }
        }
    }

    @Test
    fun aWrongNetworkNodeIsRejectedBeforeAnyTransactionOrViewKeyIsProvided() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var requests = 0
        val client =
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertEquals("/get_info", request.url.encodedPath)
                    respond("""{"status":"OK","nettype":"stagenet"}""")
                }
            ) {
                install(HttpTimeout)
            }
        val scanner =
            LocalMoneroScanner(
                client,
                { error("A wrong network must not receive view data") },
                dispatcher,
            )
        val watch =
            MoneroWatchWallet(
                "4Ahp23WfMrMFK3wYL2hLWQFGt87ZTeRkufS6JoQZu6MEFDokAQeGWmu9MA3GFq1yVLSJQbKJqVAn9F9DLYGpRzRAEXqAXKM",
                "01" + "00".repeat(31),
                0,
                emptyList(),
            )
        try {
            assertEquals(
                InputError.NETWORK_MISMATCH,
                assertFailsWith<InputException> { scanner.scan(watch) }.reason,
            )
            assertEquals(
                InputError.NETWORK_MISMATCH,
                assertFailsWith<InputException> {
                        scanner.submitTransfer(MoneroNetwork.MAINNET, "a".repeat(64), "0123")
                    }
                    .reason,
            )
            assertEquals(2, requests)
            assertFailsWith<InputException> { scanner.submitTransfer("a".repeat(64), "0123") }
            assertEquals(2, requests)
            assertEquals(
                InputError.NETWORK_MISMATCH,
                assertFailsWith<InputException> {
                        scanner.prepareTransfer(
                            watch,
                            "5Aur6tRd1TTFK3wYL2hLWQFGt87ZTeRkufS6JoQZu6MEFDokAQeGWmu9MA3GFq1yVLSJQbKJqVAn9F9DLYGpRzRAETHfXkW",
                            "1",
                        )
                    }
                    .reason,
            )
        } finally {
            scanner.clear()
            client.close()
            Dispatchers.resetMain()
        }
    }
}
