package pub.airlock

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import pub.airlock.data.ProductionWalletNetwork
import pub.airlock.domain.*

class NetworkPriceTest {
    @Test
    fun missingBrlaQuoteIsFilledWithoutChangingTheOtherNetworkPrices() = runTest {
        val hosts = mutableListOf<String>()
        val client =
            HttpClient(
                MockEngine { request ->
                    hosts += request.url.host
                    val body =
                        when (request.url.host) {
                            "api.airlock.pub" -> {
                                assertEquals("POL,USDC,BRLA", request.url.parameters["coins"])
                                """{"code":200,"data":{"POL":0.06,"USDC":1},"failed":["BRLA"]}"""
                            }
                            "api.coingecko.com" -> {
                                assertEquals("brla-digital-brla", request.url.parameters["ids"])
                                assertEquals("usd", request.url.parameters["vs_currencies"])
                                """{"brla-digital-brla":{"usd":0.175092}}"""
                            }
                            else -> error("Unexpected price source")
                        }
                    respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
            ) {
                install(ContentNegotiation) { json() }
            }
        try {
            val network =
                ProductionWalletNetwork(client) {
                    VaultSnapshot(networkSettings = NetworkSettings(NetworkProvider.AIRLOCK))
                }
            assertEquals(
                mapOf("POL" to "0.06", "USDC" to "1", "BRLA" to "0.175092"),
                network.prices(listOf("POL", "USDC", "BRLA")),
            )
            assertEquals(listOf("api.airlock.pub", "api.coingecko.com"), hosts)
        } finally {
            client.close()
        }
    }

    @Test
    fun anExistingBrlaQuoteDoesNotTriggerAnotherPriceRequest() = runTest {
        var requests = 0
        val client =
            HttpClient(
                MockEngine { request ->
                    requests++
                    assertEquals("api.airlock.pub", request.url.host)
                    respond(
                        """{"code":200,"data":{"BRLA":0.18}}""",
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            ) {
                install(ContentNegotiation) { json() }
            }
        try {
            val network =
                ProductionWalletNetwork(client) {
                    VaultSnapshot(networkSettings = NetworkSettings(NetworkProvider.AIRLOCK))
                }
            assertEquals(mapOf("BRLA" to "0.18"), network.prices(listOf("BRLA")))
            assertEquals(1, requests)
        } finally {
            client.close()
        }
    }

    @Test
    fun unavailableSupplementaryQuotePreservesKnownPricesWithoutInventingZero() = runTest {
        val client =
            HttpClient(
                MockEngine { request ->
                    if (request.url.host == "api.airlock.pub") {
                        respond(
                            """{"code":200,"data":{"POL":0.06},"failed":["BRLA"]}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else respond("unavailable", HttpStatusCode.ServiceUnavailable)
                }
            ) {
                install(ContentNegotiation) { json() }
            }
        try {
            val network =
                ProductionWalletNetwork(client) {
                    VaultSnapshot(networkSettings = NetworkSettings(NetworkProvider.AIRLOCK))
                }
            assertEquals(mapOf("POL" to "0.06"), network.prices(listOf("POL", "BRLA")))
        } finally {
            client.close()
        }
    }

    @Test
    fun metalsUseExplicitMarketIdsAndNeverTreatSilverNzAsAnotherSilverToken() = runTest {
        val hosts = mutableListOf<String>()
        val client =
            HttpClient(
                MockEngine { request ->
                    hosts += request.url.host
                    if (request.url.host == "api.airlock.pub") {
                        assertEquals("ETH", request.url.parameters["coins"])
                        respond(
                            """{"code":200,"data":{"ETH":3000}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        assertEquals("api.coingecko.com", request.url.host)
                        assertEquals(
                            "pax-gold,kinesis-silver,matrixdock-silver",
                            request.url.parameters["ids"],
                        )
                        respond(
                            """{"pax-gold":{"usd":4200.123456},"kinesis-silver":{"usd":48.2},"matrixdock-silver":{"usd":47}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
            ) {
                install(ContentNegotiation) { json() }
            }
        try {
            val network =
                ProductionWalletNetwork(client) {
                    VaultSnapshot(networkSettings = NetworkSettings(NetworkProvider.AIRLOCK))
                }
            assertEquals(
                mapOf("ETH" to "3000", "PAXG" to "4200.123456", "KAG" to "48.2", "XAGM" to "47"),
                network.prices(listOf("ETH", "PAXG", "KAG", "XAGM", "SilverNZ")),
            )
            assertEquals(listOf("api.airlock.pub", "api.coingecko.com"), hosts)
        } finally {
            client.close()
        }
    }

    @Test
    fun unavailableOrInvalidMetalPricesRemainUnknown() = runTest {
        for (body in
            listOf(null, """{"pax-gold":{"usd":-1},"matrixdock-silver":{"usd":"invalid"}}""")) {
            val client =
                HttpClient(
                    MockEngine {
                        if (body == null) respond("unavailable", HttpStatusCode.TooManyRequests)
                        else
                            respond(
                                body,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                    }
                )
            try {
                val network = ProductionWalletNetwork(client) { VaultSnapshot() }
                assertEquals(emptyMap(), network.prices(listOf("PAXG", "XAGM", "SilverNZ")))
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun silverNzWithoutOtherAssetsDoesNotQueryAnUnverifiedPriceFeed() = runTest {
        val client = HttpClient(MockEngine { error("No verified SilverNZ price feed") })
        try {
            assertEquals(
                emptyMap(),
                ProductionWalletNetwork(client) { VaultSnapshot() }.prices(listOf("SilverNZ")),
            )
        } finally {
            client.close()
        }
    }
}
