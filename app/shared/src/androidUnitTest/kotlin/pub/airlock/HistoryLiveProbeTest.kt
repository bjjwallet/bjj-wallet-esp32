package pub.airlock

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import pub.airlock.data.ProductionWalletNetwork
import pub.airlock.domain.*

/** Opt-in, read-only live checks. Input contains public addresses, never vault data or keys. */
class HistoryLiveProbeTest {
    @Test
    fun publicProtocolReadersAcceptCurrentResponses() = runBlocking {
        assumeTrue(
            "Set AIRLOCK_HISTORY_LIVE_INPUT to a public-address fixture to run live checks",
            System.getenv("AIRLOCK_HISTORY_LIVE_INPUT") != null,
        )
        val inputs =
            Json.parseToJsonElement(
                    File(requireNotNull(System.getenv("AIRLOCK_HISTORY_LIVE_INPUT"))).readText()
                )
                .jsonArray
        val wire =
            HttpClient(OkHttp) {
                followRedirects = false
                install(HttpTimeout) {
                    requestTimeoutMillis = 30000
                    connectTimeoutMillis = 10000
                }
            }
        val client =
            HttpClient(
                MockEngine { request ->
                    val response =
                        wire.request(request.url) {
                            method = request.method
                            if (request.method == io.ktor.http.HttpMethod.Post) {
                                headers.append(
                                    io.ktor.http.HttpHeaders.ContentType,
                                    "application/json",
                                )
                                setBody(request.body.toByteArray().decodeToString())
                            }
                        }
                    val payload = response.bodyAsText()
                    if (request.url.host.contains("solana")) {
                        val error =
                            runCatching { Json.parseToJsonElement(payload).jsonObject["error"] }
                                .getOrNull()
                        if (error != null) println("Public Solana RPC diagnostic: $error")
                    }
                    respond(payload, response.status, response.headers)
                }
            ) {
                expectSuccess = true
                followRedirects = false
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }
        val network = ProductionWalletNetwork(client, snapshot = { VaultSnapshot() })
        val results = mutableListOf<JsonObject>()
        try {
            for (input in inputs) {
                val row = input.jsonObject
                val coin = CoinCatalog.get(row.getValue("coin").jsonPrimitive.content)
                val native =
                    Asset(
                        coin.coin,
                        coin.coin,
                        coin.coin,
                        coin.symbol,
                        coin.name,
                        row.getValue("address").jsonPrimitive.content,
                        coin.icon,
                        coin.decimals,
                    )
                val symbol = row["symbol"]?.jsonPrimitive?.content
                val asset =
                    if (symbol == null || symbol == coin.symbol) native
                    else
                        Stablecoins.forNetwork(coin.coin)
                            .single { it.symbol == symbol }
                            .asset(native)
                val result =
                    try {
                        val page = network.transactionHistory(asset)
                        page.transfers.forEach {
                            assertFalse(LedgerAmount.decimal(it.amount).startsWith('-'))
                        }
                        buildJsonObject {
                            put("coin", coin.coin)
                            put("symbol", asset.symbol)
                            put("ok", true)
                            put("rows", page.transfers.size)
                            put("has_more", page.nextCursor != null)
                        }
                    } catch (failure: Exception) {
                        buildJsonObject {
                            put("coin", coin.coin)
                            put("symbol", asset.symbol)
                            put("ok", false)
                            put("error", failure.toString())
                        }
                    }
                results += result
                println(result)
                System.getenv("AIRLOCK_HISTORY_LIVE_OUTPUT")?.let {
                    File(it).writeText(JsonArray(results).toString())
                }
            }
        } finally {
            client.close()
            wire.close()
        }
        assertTrue(
            results.all { it["ok"] == JsonPrimitive(true) },
            results.filter { it["ok"] != JsonPrimitive(true) }.toString(),
        )
    }
}
