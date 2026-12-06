package pub.airlock.data.network

import fr.acinq.bitcoin.Base58
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import pub.airlock.domain.*

/**
 * Signatures are only an index. Amounts use integer pre/post balances in confirmed transactions.
 */
internal class SolanaHistory(private val http: HistoryTransport) {
    private val endpoints =
        listOf(
            "https://solana-rpc.publicnode.com",
            "https://api.mainnet-beta.solana.com",
            "https://api.mainnet.solana.com",
        )
    private val verified = mutableSetOf<String>()
    private val verification = Mutex()

    private suspend fun rpc(method: String, args: JsonArray): JsonElement {
        var last: ProviderFailure? = null
        for (endpoint in endpoints) {
            try {
                verification.withLock {
                    if (endpoint !in verified) {
                        val genesis =
                            http
                                .rpc(endpoint, "getGenesisHash", JsonArray(emptyList()))
                                .stringValue()
                        if (genesis != MAINNET_GENESIS) throw ProviderFailure(Failure.WRONG_CHAIN)
                        verified += endpoint
                    }
                }
                val result = http.rpc(endpoint, method, args)
                if (method == "getTransaction" && result == JsonNull)
                    throw ProviderFailure(Failure.UNAVAILABLE)
                return result
            } catch (failure: ProviderFailure) {
                if (failure.kind in setOf(Failure.WRONG_CHAIN, Failure.INVALID_RESPONSE))
                    throw failure
                last = failure
            }
        }
        throw last ?: ProviderFailure(Failure.UNAVAILABLE)
    }

    companion object {
        const val MAINNET_GENESIS = "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d"
    }

    suspend fun history(asset: Asset, cursor: String?): TransactionPage {
        val token = asset.contract.isNotEmpty()
        val previous = opaqueCursor(cursor)
        val sources = linkedMapOf<String, String?>()
        if (previous != null)
            previous.forEach { (key, value) ->
                requireInput(
                    Regex("[1-9A-HJ-NP-Za-km-z]{32,44}").matches(key),
                    InputError.INVALID_QUOTE,
                )
                sources[key] = (value as? JsonPrimitive)?.contentOrNull
            }
        else {
            sources[asset.address] = null
            if (token) {
                val associated =
                    Base58.encode(
                        SolanaTokenAddress.associated(
                            asset.address,
                            asset.contract,
                            SolanaNetwork.tokenProgram(asset),
                        )
                    )
                sources[associated] = null
                val accounts =
                    rpc(
                            "getTokenAccountsByOwner",
                            buildJsonArray {
                                add(asset.address)
                                add(buildJsonObject { put("mint", asset.contract) })
                                add(
                                    buildJsonObject {
                                        put("encoding", "jsonParsed")
                                        put("commitment", "confirmed")
                                    }
                                )
                            },
                        )
                        .jsonObject
                        .array("value")
                for (account in accounts) sources[account.jsonObject.text("pubkey")] = null
            }
        }
        requireInput(sources.size <= 128, InputError.PUBLIC_DATA_INVALID)
        val indices =
            historyParallel(sources.entries.filter { it.value != "!" }.take(8)) { (address, before)
                ->
                val config = buildJsonObject {
                    put("limit", 10)
                    put("commitment", "confirmed")
                    before?.let { put("before", it) }
                }
                val rows =
                    rpc(
                        "getSignaturesForAddress",
                        buildJsonArray {
                            add(address)
                            add(config)
                        },
                    )
                        as? JsonArray ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
                require(rows.size <= 10)
                address to rows.map { it.jsonObject }
            }
        val next = sources.toMutableMap()
        indices.forEach { (address, rows) ->
            next[address] = if (rows.size == 10) rows.last().text("signature") else "!"
        }
        val signatures =
            indices
                .flatMap { it.second }
                .distinctBy { it.text("signature") }
                .sortedByDescending { it.text("slot").toLong() }
        val downloaded =
            historyParallel(signatures) { index ->
                val signature = index.text("signature")
                val tx =
                    rpc(
                        "getTransaction",
                        buildJsonArray {
                            add(signature)
                            add(
                                buildJsonObject {
                                    put("encoding", "jsonParsed")
                                    put("commitment", "confirmed")
                                    put("maxSupportedTransactionVersion", 0)
                                }
                            )
                        },
                    )
                        as? JsonObject ?: throw ProviderFailure(Failure.UNAVAILABLE)
                signature to tx
            }
        val transactions =
            downloaded
                .map { (signature, tx) ->
                    val transaction = tx.obj("transaction")
                    require(transaction.array("signatures").any { it.stringValue() == signature })
                    val meta = tx.obj("meta")
                    val keys =
                        transaction.obj("message").array("accountKeys").map {
                            if (it is JsonObject) it.text("pubkey") else it.stringValue()
                        }
                    val status =
                        if (meta["err"] == JsonNull) TransferStatus.CONFIRMED
                        else TransferStatus.FAILED
                    if (token) {
                        fun balance(name: String): String {
                            val balances =
                                meta[name] as? JsonArray
                                    ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
                            return balances
                                .map { it.jsonObject }
                                .filter { row ->
                                    row.text("mint") == asset.contract &&
                                        (row.optionalText("owner") == asset.address ||
                                            keys.getOrNull(row.text("accountIndex").toInt()) in
                                                sources.keys - asset.address)
                                }
                                .fold("0") { total, row ->
                                    val quantity = row.obj("uiTokenAmount")
                                    if (quantity.text("decimals").toInt() != asset.decimals)
                                        throw ProviderFailure(Failure.INVALID_RESPONSE)
                                    val account =
                                        keys.getOrNull(row.text("accountIndex").toInt())
                                            ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
                                    if (account !in next) next[account] = null
                                    Amount.add(total, quantity.historyAtomic("amount"))
                                }
                        }
                        val before = balance("preTokenBalances")
                        val after = balance("postTokenBalances")
                        netTransfer(
                            asset,
                            signature,
                            Amount.display(before, asset.decimals),
                            Amount.display(after, asset.decimals),
                            status = status,
                        )
                    } else {
                        val indexOfOwner = keys.indexOf(asset.address)
                        require(indexOfOwner >= 0)
                        val before =
                            atomicInteger(meta.array("preBalances")[indexOfOwner].stringValue())
                        var after =
                            atomicInteger(meta.array("postBalances")[indexOfOwner].stringValue())
                        if (indexOfOwner == 0) after = Amount.add(after, meta.historyAtomic("fee"))
                        netTransfer(
                            asset,
                            signature,
                            Amount.display(before, 9),
                            Amount.display(after, 9),
                            status = status,
                        )
                    }
                }
                .filterNotNull()
        val hasMore = next.values.any { it != "!" }
        return TransactionPage(
            transactions,
            if (hasMore)
                buildJsonObject {
                        next.forEach { (address, before) ->
                            put(address, before?.let(::JsonPrimitive) ?: JsonNull)
                        }
                    }
                    .toString()
            else null,
        )
    }
}
