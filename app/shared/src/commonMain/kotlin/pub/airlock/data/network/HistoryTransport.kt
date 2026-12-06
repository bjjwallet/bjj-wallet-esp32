package pub.airlock.data.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Read-only history calls may retry; submission and signing never use this transport. */
internal class HistoryTransport(private val http: ProviderTransport) {
    private val solanaGate = Mutex()
    private val blockchairGate = Mutex()

    private suspend fun slot(url: String) {
        if (
            url.startsWith("https://api.mainnet-beta.solana.com") ||
                url.startsWith("https://api.mainnet.solana.com") ||
                url.startsWith("https://solana-rpc.publicnode.com")
        )
            solanaGate.withLock { delay(1100) }
        if (url.startsWith("https://api.blockchair.com")) blockchairGate.withLock { delay(250) }
    }

    private suspend fun <T> read(url: String, action: suspend () -> T): T {
        for (attempt in 0..2) {
            slot(url)
            try {
                return action()
            } catch (failure: ProviderFailure) {
                if (
                    attempt == 2 ||
                        failure.kind !in setOf(Failure.UNAVAILABLE, Failure.RATE_LIMITED)
                )
                    throw failure
                delay(if (attempt == 0) 2000 else 5000)
            }
        }
        error("unreachable")
    }

    suspend fun json(
        url: String,
        body: JsonObject? = null,
        query: List<Pair<String, String>> = emptyList(),
    ): JsonObject = read(url) { http.json(url, body, query) }

    suspend fun explorer(url: String, body: String? = null, jsonBody: Boolean = false): String =
        read(url) { http.explorer(url, body, jsonBody) }

    suspend fun rpc(url: String, method: String, args: JsonArray): JsonElement {
        require(
            method in
                setOf(
                    "eth_chainId",
                    "eth_blockNumber",
                    "eth_getLogs",
                    "eth_getTransactionByHash",
                    "eth_getTransactionReceipt",
                    "eth_getBlockByNumber",
                    "getGenesisHash",
                    "getTokenAccountsByOwner",
                    "getSignaturesForAddress",
                    "getTransaction",
                )
        )
        return read(url) { http.rpc(url, method, args) }
    }
}
