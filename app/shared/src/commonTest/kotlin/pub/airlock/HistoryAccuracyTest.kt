package pub.airlock

import fr.acinq.bitcoin.Base58Check
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import pub.airlock.data.*
import pub.airlock.data.network.*
import pub.airlock.domain.*

class HistoryAccuracyTest {
    private fun client(body: String) =
        HttpClient(
            MockEngine {
                respond(
                    body,
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        )

    private val owner = "0x" + "11".repeat(32)

    @Test
    fun suiTransferAmountExcludesGasAndDoesNotNeedAnOldGasObjectVersion() = runTest {
        val asset = Asset("sui", "sui", "sui", "SUI", "Sui", owner, "", 9)
        val response =
            """{"data":{"transactions":{"pageInfo":{"hasPreviousPage":false},"nodes":[{"digest":"test-digest","sender":{"address":"$owner"},"gasInput":{"gasSponsor":{"address":"$owner"}},"effects":{"status":"SUCCESS","gasEffects":{"gasSummary":{"computationCost":"950","storageCost":"100","storageRebate":"50"}},"balanceChanges":{"pageInfo":{"hasNextPage":false},"nodes":[{"amount":"-1000001000","coinType":{"repr":"0x2::sui::SUI"},"owner":{"address":"$owner"}}]}}}]}}}"""
        val http = client(response)
        try {
            val page =
                ProductionWalletNetwork(http, snapshot = { VaultSnapshot() })
                    .transactionHistory(asset)
            assertEquals("1", page.transfers.single().amount)
            assertFalse(page.transfers.single().incoming)
        } finally {
            http.close()
        }
    }

    @Test
    fun xrplUsesTheActualLedgerDeltaForPartialPaymentsAndTinyIssuedAmounts() = runTest {
        val token = Stablecoins.forNetwork("ripple").single { it.symbol == "RLUSD" }
        val asset = token.asset(Asset("xrp", "xrp", "ripple", "XRP", "XRP", "holder", "", 6))
        val currency = token.contract.substringBefore('.')
        val issuer = token.contract.substringAfter('.')
        val response =
            """{"result":{"account":"holder","transactions":[{"validated":true,"tx":{"hash":"${"a".repeat(64)}","Account":"sender","Fee":"12","Amount":{"currency":"$currency","issuer":"$issuer","value":"1000000"}},"meta":{"TransactionResult":"tesSUCCESS","delivered_amount":{"currency":"$currency","issuer":"$issuer","value":"1e-20"},"AffectedNodes":[{"ModifiedNode":{"LedgerEntryType":"RippleState","FinalFields":{"Balance":{"currency":"$currency","value":"1e-20"},"LowLimit":{"issuer":"holder"},"HighLimit":{"issuer":"$issuer"}},"PreviousFields":{"Balance":{"currency":"$currency","value":"0"}}}}]}}]}}"""
        val http = client(response)
        try {
            val tx =
                ProductionWalletNetwork(http, snapshot = { VaultSnapshot() })
                    .transactionHistory(asset)
                    .transfers
                    .single()
            assertEquals("0.00000000000000000001", tx.amount)
            assertTrue(tx.incoming)
            assertEquals("0,00000000000000000001", CoinAmount.history(tx.amount, "pt"))
        } finally {
            http.close()
        }
    }

    @Test
    fun nativeContractReceiptsAreNotLostWhenTheOuterTransactionValueIsZero() = runTest {
        val address = "0x" + "11".repeat(20)
        val peer = "0x" + "22".repeat(20)
        val hash = "0x" + "a".repeat(64)
        for (id in listOf("hyperevm", "avalanche")) {
            val coin = CoinCatalog.get(id)
            val asset = Asset(id, id, id, coin.symbol, coin.name, address, coin.icon, coin.decimals)
            val http =
                HttpClient(
                    MockEngine { request ->
                        val body =
                            if (request.method == HttpMethod.Post)
                                Json.parseToJsonElement(request.body.toByteArray().decodeToString())
                                    .jsonObject
                            else null
                        val method = body?.optionalText("method")
                        val response =
                            when (method) {
                                "eth_chainId" ->
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"${EvmEncoding.hex(EvmNetworks.chainIds.getValue(id).toString())}\"}"
                                "eth_getTransactionByHash" ->
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"hash\":\"$hash\",\"from\":\"$peer\",\"to\":\"$address\",\"value\":\"0x0\"}}"
                                "eth_getTransactionReceipt" ->
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"transactionHash\":\"$hash\",\"status\":\"0x1\"}}"
                                else ->
                                    when {
                                        request.url.encodedPath.endsWith("internal-calls") ->
                                            "{\"success\":true,\"has_more\":false,\"internal_calls\":[{\"tx_hash\":\"$hash\",\"call_index\":7,\"depth\":1,\"call_type\":\"CALL\",\"from_address\":\"$peer\",\"to_address\":\"$address\",\"value\":\"1\",\"success\":true}]}"
                                        request.url.encodedPath.endsWith("indexed/transactions") ->
                                            "{\"success\":true,\"total\":1,\"transactions\":[{\"tx_hash\":\"$hash\"}]}"
                                        request.url.parameters["action"] == "txlistinternal" ->
                                            "{\"status\":\"1\",\"result\":[{\"hash\":\"$hash\",\"traceId\":\"0_1\",\"type\":\"call\",\"isError\":\"0\",\"from\":\"$peer\",\"to\":\"$address\",\"value\":\"1\"}]}"
                                        else ->
                                            "{\"status\":\"1\",\"result\":[{\"hash\":\"$hash\"}]}"
                                    }
                            }
                        respond(
                            response,
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                )
            try {
                val transfer =
                    ProductionWalletNetwork(http, snapshot = { VaultSnapshot() })
                        .transactionHistory(asset)
                        .transfers
                        .single()
                assertEquals("0.000000000000000001", transfer.amount, id)
                assertTrue(transfer.incoming, id)
            } finally {
                http.close()
            }
        }
    }

    @Test
    fun hyperevmKeepsPagingPastTheCappedTotalAndContinuesBeyondTheMaximumIndexOffset() = runTest {
        val address = "0x" + "11".repeat(20)
        val hash = "0x" + "a".repeat(64)
        val asset = Asset("hype", "hype", "hyperevm", "HYPE", "HyperEVM", address, "", 18)
        var indexedPages = 0
        var scannedBlocks = 0
        val http =
            HttpClient(
                MockEngine { request ->
                    val body =
                        Json.parseToJsonElement(request.body.toByteArray().decodeToString())
                            .jsonObject
                    val response =
                        when (body.optionalText("method")) {
                            "eth_chainId" -> "{\"result\":\"0x3e7\"}"
                            "eth_getTransactionByHash" ->
                                "{\"result\":{\"hash\":\"$hash\",\"from\":\"$address\",\"to\":\"$address\",\"value\":\"0x0\"}}"
                            "eth_getBlockByNumber" -> {
                                scannedBlocks++
                                "{\"result\":{\"transactions\":[]}}"
                            }
                            else ->
                                if (request.url.encodedPath.endsWith("internal-calls")) {
                                    "{\"success\":true,\"has_more\":false,\"internal_calls\":[]}"
                                } else {
                                    indexedPages++
                                    "{\"success\":true,\"total\":10000,\"transactions\":[" +
                                        List(20) { "{\"tx_hash\":\"$hash\",\"block_number\":100}" }
                                            .joinToString(",") +
                                        "]}"
                                }
                        }
                    val payload =
                        if (body.optionalText("method") != null)
                            JsonObject(
                                    Json.parseToJsonElement(response).jsonObject +
                                        mapOf(
                                            "jsonrpc" to JsonPrimitive("2.0"),
                                            "id" to JsonPrimitive(1),
                                        )
                                )
                                .toString()
                        else response
                    respond(
                        payload,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            )
        try {
            val network = ProductionWalletNetwork(http, snapshot = { VaultSnapshot() })
            val tenThousand =
                network.transactionHistory(
                    asset,
                    """{"source":"hypurr","offset":9980,"internal_done":true}""",
                )
            assertNotNull(tenThousand.nextCursor, "A capped total must not mean end of history")
            val boundary =
                network.transactionHistory(
                    asset,
                    """{"source":"hypurr","offset":99000,"internal_done":true}""",
                )
            assertEquals("100", opaqueCursor(boundary.nextCursor)?.text("normal_end"))
            val older = network.transactionHistory(asset, boundary.nextCursor)
            assertEquals(2, indexedPages)
            assertEquals(20, scannedBlocks)
            assertEquals("80", opaqueCursor(older.nextCursor)?.text("normal_end"))
        } finally {
            http.close()
        }
    }

    @Test
    fun internalTrxIsReadFromTheConfirmedReceiptEvenIfTheIndexHasARoundedAmount() = runTest {
        val address = Base58Check.encode(0x41.toByte(), ByteArray(20) { 1 })
        val asset = Asset("trx", "trx", "tron", "TRX", "Tron", address, "", 6)
        val hash = "a".repeat(64)
        val http =
            HttpClient(
                MockEngine { request ->
                    val response =
                        when {
                            request.url.host == "apilist.tronscanapi.com" ->
                                "{\"data\":[{\"hash\":\"$hash\",\"call_value\":\"-0.000000\",\"timestamp\":1}]}"
                            request.url.encodedPath.contains("walletsolidity") ->
                                "{\"id\":\"$hash\",\"internal_transactions\":[{\"caller_address\":\"41${"02".repeat(20)}\",\"transferTo_address\":\"41${"01".repeat(20)}\",\"rejected\":false,\"callValueInfo\":[{\"callValue\":1}]}]}"
                            else -> "{\"success\":true,\"data\":[],\"meta\":{}}"
                        }
                    respond(
                        response,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            )
        try {
            val transfer =
                ProductionWalletNetwork(http, snapshot = { VaultSnapshot() })
                    .transactionHistory(asset)
                    .transfers
                    .single()
            assertEquals("0.000001", transfer.amount)
            assertTrue(transfer.incoming)
        } finally {
            http.close()
        }
    }

    @Test
    fun onlyReadOnlyHistoryCallsAreRetried() = runTest {
        var reads = 0
        val http =
            HttpClient(
                MockEngine {
                    reads++
                    if (reads == 1) respond("", HttpStatusCode.ServiceUnavailable)
                    else
                        respond(
                            """{"jsonrpc":"2.0","id":1,"result":"0x1"}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                }
            )
        try {
            val transport = HistoryTransport(ProviderTransport(http))
            assertEquals(
                "0x1",
                transport
                    .rpc("https://public.example", "eth_chainId", JsonArray(emptyList()))
                    .jsonPrimitive
                    .content,
            )
            assertEquals(2, reads)
            assertFailsWith<IllegalArgumentException> {
                transport.rpc(
                    "https://public.example",
                    "eth_sendRawTransaction",
                    JsonArray(emptyList()),
                )
            }
            assertEquals(2, reads)
        } finally {
            http.close()
        }
    }
}
