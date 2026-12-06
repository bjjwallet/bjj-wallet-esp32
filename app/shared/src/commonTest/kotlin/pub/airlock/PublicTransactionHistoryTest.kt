package pub.airlock

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import pub.airlock.data.*
import pub.airlock.data.network.*
import pub.airlock.domain.*

class PublicTransactionHistoryTest {
    private val owner = "0x1111111111111111111111111111111111111111"
    private val other = "0x2222222222222222222222222222222222222222"
    private val hash = "0x" + "a".repeat(64)

    private fun token(coin: String = "polygon", symbol: String = "BRLA"): Asset {
        val native = CoinCatalog.get(coin)
        return Stablecoins.tokens
            .single { it.coin == coin && it.symbol == symbol }
            .asset(
                Asset(
                    "native",
                    "account",
                    coin,
                    native.symbol,
                    native.name,
                    owner,
                    native.icon,
                    native.decimals,
                )
            )
    }

    private fun event(
        asset: Asset,
        index: Int,
        from: String = other,
        to: String = owner,
        amount: String = "1",
        block: Long = 30000,
    ) = buildJsonObject {
        put("address", asset.contract)
        put(
            "topics",
            buildJsonArray {
                add(PublicTransactionHistory.TRANSFER_TOPIC)
                add("0x" + from.drop(2).padStart(64, '0'))
                add("0x" + to.drop(2).padStart(64, '0'))
            },
        )
        put("data", "0x" + EvmEncoding.hex(amount).drop(2).padStart(64, '0'))
        put("transactionHash", hash)
        put("blockNumber", EvmEncoding.hex(block.toString()))
        put("logIndex", EvmEncoding.hex(index.toString()))
        put("removed", false)
    }

    private fun network(
        asset: Asset,
        logs: (JsonObject) -> JsonArray,
        chainId: Long = EvmNetworks.chainIds.getValue(asset.coin),
    ): Pair<ProductionWalletNetwork, HttpClient> {
        val client =
            HttpClient(
                MockEngine { request ->
                    val body =
                        Json.parseToJsonElement(request.body.toByteArray().decodeToString())
                            .jsonObject
                    val result: JsonElement =
                        when (body.getValue("method").jsonPrimitive.content) {
                            "eth_chainId" -> JsonPrimitive(EvmEncoding.hex(chainId.toString()))
                            "eth_blockNumber" -> JsonPrimitive("0x7530") // 30000
                            "eth_getLogs" ->
                                logs(body.getValue("params").jsonArray.single().jsonObject)
                            else -> error("Unexpected request: $request")
                        }
                    respond(
                        buildJsonObject {
                                put("jsonrpc", "2.0")
                                put("id", 1)
                                put("result", result)
                            }
                            .toString(),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            )
        return ProductionWalletNetwork(client, snapshot = { VaultSnapshot() }) to client
    }

    @Test
    fun brlaIncomingAndOutgoingUseExactEventsWithDefaultBitcoinProvider() = runTest {
        val asset = token()
        val (network, client) =
            network(
                asset,
                { query ->
                    assertEquals(asset.contract, query.getValue("address").jsonPrimitive.content)
                    assertTrue(query.getValue("fromBlock").jsonPrimitive.content != "0x0")
                    val topics = query.getValue("topics").jsonArray
                    if (topics.size == 2)
                        JsonArray(listOf(event(asset, 1, owner, other, "1000000000000000001")))
                    else JsonArray(listOf(event(asset, 2), event(asset, 3, amount = "2")))
                },
            )
        try {
            val page = network.transactionHistory(asset)
            assertEquals(
                listOf("0.000000000000000002", "0.000000000000000001", "1.000000000000000001"),
                page.transfers.map { it.amount },
            )
            assertEquals(listOf(true, true, false), page.transfers.map { it.incoming })
            assertEquals("20000", page.nextCursor)
            assertEquals(3, TransferHistory.merge(emptyList(), page.transfers).size)
        } finally {
            client.close()
        }
    }

    @Test
    fun allEvmTokensHaveHistoryIndependentOfSelectedBalanceProvider() = runTest {
        for (definition in Stablecoins.tokens.filter { it.coin in EvmNetworks.chainIds }) {
            val asset = token(definition.coin, definition.symbol)
            val (network, client) =
                network(
                    asset,
                    { query ->
                        if (query.getValue("topics").jsonArray.size == 3)
                            JsonArray(listOf(event(asset, 1)))
                        else JsonArray(emptyList())
                    },
                )
            try {
                assertEquals(
                    Amount.display("1", asset.decimals),
                    network.transactionHistory(asset).transfers.single().amount,
                    "${asset.coin}:${asset.symbol}",
                )
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun brlaRegressionKeepsTheExactReceivedAmountFromTheReportedTransaction() = runTest {
        val asset = token()
        val (network, client) =
            network(
                asset,
                { query ->
                    if (query.getValue("topics").jsonArray.size == 3)
                        JsonArray(listOf(event(asset, 1, amount = "5906814574088471857")))
                    else JsonArray(emptyList())
                },
            )
        try {
            val tx = network.transactionHistory(asset).transfers.single()
            assertTrue(tx.incoming)
            assertEquals("5.906814574088471857", tx.amount)
            assertEquals(
                "5,906814574088471857",
                CoinAmount.display(tx.amount, asset.decimals, "pt"),
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun nativeEvmHistoryRecoversPrecisionThatTheIndexRoundedAway() = runTest {
        val asset = Asset("eth", "account", "ethereum", "ETH", "Ethereum", owner, "", 18)
        val client =
            HttpClient(
                MockEngine { request ->
                    val result =
                        if (request.method == HttpMethod.Get) {
                            assertTrue(request.url.encodedPath.contains("/addresses/"))
                            // Only the hash is trusted; the index rounded one wei to zero.
                            if (request.url.encodedPath.endsWith("internal-transactions"))
                                "{\"items\":[],\"next_page_params\":null}"
                            else
                                "{\"items\":[{\"hash\":\"$hash\",\"value\":\"0.00000000\"}],\"next_page_params\":null}"
                        } else {
                            val method =
                                Json.parseToJsonElement(request.body.toByteArray().decodeToString())
                                    .jsonObject
                                    .getValue("method")
                                    .jsonPrimitive
                                    .content
                            val value: JsonElement =
                                when (method) {
                                    "eth_chainId" -> JsonPrimitive("0x1")
                                    "eth_getTransactionByHash" ->
                                        buildJsonObject {
                                            put("hash", hash)
                                            put("from", other)
                                            put("to", owner)
                                            put("value", "0x1")
                                        }
                                    "eth_getTransactionReceipt" ->
                                        buildJsonObject {
                                            put("transactionHash", hash)
                                            put("status", "0x1")
                                        }
                                    else -> error(method)
                                }
                            buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("id", 1)
                                    put("result", value)
                                }
                                .toString()
                        }
                    respond(
                        result,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            ) {
                install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json() }
            }
        try {
            val network = ProductionWalletNetwork(client, snapshot = { VaultSnapshot() })
            assertEquals(
                "0.000000000000000001",
                network.transactionHistory(asset).transfers.single().amount,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun emptyIntervalsHaveCursorAndOlderIntervalsCanBeLoaded() = runTest {
        val asset = token()
        val (network, client) = network(asset, { JsonArray(emptyList()) })
        try {
            val first = network.transactionHistory(asset)
            assertTrue(first.transfers.isEmpty())
            assertEquals("0", first.nextCursor)
            assertNull(network.transactionHistory(asset, first.nextCursor).nextCursor)
            assertFailsWith<InputException> {
                network.transactionHistory(asset, "https://evil.example")
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun publicIndexFailuresNeverMasqueradeAsEmptyHistory() = runTest {
        val client =
            HttpClient(MockEngine { error("Unsupported routes must not query another chain") })
        val network = ProductionWalletNetwork(client, snapshot = { VaultSnapshot() })
        try {
            for (id in listOf("stellar", "cardano", "base", "hyperevm", "robinhood")) {
                val coin = CoinCatalog.get(id)
                val asset =
                    Asset(id, id, id, coin.symbol, coin.name, owner, coin.icon, coin.decimals)
                assertEquals(
                    InputError.PROVIDER_UNAVAILABLE,
                    assertFailsWith<InputException> { network.transactionHistory(asset) }.reason,
                    id,
                )
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun rejectsWrongChainAndUnrelatedContractResponses() = runTest {
        val asset = token()
        val (wrongChain, firstClient) = network(asset, { JsonArray(emptyList()) }, chainId = 1)
        try {
            assertEquals(
                InputError.NETWORK_MISMATCH,
                assertFailsWith<InputException> { wrongChain.transactionHistory(asset) }.reason,
            )
        } finally {
            firstClient.close()
        }
        val (bad, secondClient) =
            network(
                asset,
                {
                    JsonArray(
                        listOf(JsonObject(event(asset, 1) + ("address" to JsonPrimitive(other))))
                    )
                },
            )
        try {
            assertEquals(
                InputError.PROVIDER_UNAVAILABLE,
                assertFailsWith<InputException> { bad.transactionHistory(asset) }.reason,
            )
        } finally {
            secondClient.close()
        }
    }
}
