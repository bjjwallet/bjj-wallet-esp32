package pub.airlock.data.network

import kotlinx.serialization.json.*
import pub.airlock.data.AirLockApi
import pub.airlock.domain.*

/** Direct ERC-20 events; indexed native EVM quantities are recovered from the chain. */
internal class PublicTransactionHistory(
    private val api: AirLockApi,
    private val transport: HistoryTransport,
) {
    suspend fun history(asset: Asset, cursor: String?): TransactionPage {
        if (asset.coin in EvmNetworks.chainIds && asset.contract.isNotEmpty())
            return tokenHistory(asset, cursor)
        requireInput(
            asset.coin in EvmNetworks.chainIds && asset.contract.isEmpty(),
            InputError.NETWORK_UNSUPPORTED,
        )
        return nativeHistory(asset, cursor)
    }

    private suspend fun nativeHistory(asset: Asset, cursor: String?): TransactionPage {
        verifyChain(asset)
        val state = opaqueCursor(cursor)
        return when (state?.optionalText("source")) {
            "rpc" -> scanNativeBlocks(asset, state)
            "hypurr" -> hypurrHistory(asset, state)
            "routescan" -> routescanHistory(asset, state)
            "blockscout" -> blockscoutHistory(asset, state)
            null -> {
                try {
                    when (asset.coin) {
                        "hyperevm" -> hypurrHistory(asset, null)
                        "avalanche" -> routescanHistory(asset, null)
                        "bsc" -> airlockNativeHistory(asset)
                        else -> blockscoutHistory(asset, null)
                    }
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    if (
                        asset.coin in
                            setOf(
                                "ethereum",
                                "bsc",
                                "polygon",
                                "arbitrum",
                                "avalanche",
                                "ethereumclassic",
                            )
                    ) {
                        try {
                            return airlockNativeHistory(asset)
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            /* Public index unavailable: retain a resumable chain scan. */
                        }
                    }
                    scanNativeBlocks(asset, null)
                }
            }
            else -> throw InputException(InputError.INVALID_QUOTE)
        }
    }

    private suspend fun blockscoutHistory(asset: Asset, state: JsonObject?): TransactionPage {
        val host =
            when (asset.coin) {
                "ethereum" -> "eth.blockscout.com"
                "polygon" -> "polygon.blockscout.com"
                "arbitrum" -> "arbitrum.blockscout.com"
                "ethereumclassic" -> "etc.blockscout.com"
                "base" -> "base.blockscout.com"
                "robinhood" -> "robinhoodchain.blockscout.com"
                else -> throw ProviderFailure(Failure.UNSUPPORTED)
            }
        val native = mutableListOf<Transfer>()
        val next = mutableMapOf<String, JsonElement>()
        for ((key, path) in
            listOf("normal" to "transactions", "internal" to "internal-transactions")) {
            if (state?.get(key) == JsonPrimitive(true)) {
                next[key] = JsonPrimitive(true)
                continue
            }
            val page = state?.get(key) as? JsonObject
            val response =
                transport.json(
                    "https://$host/api/v2/addresses/${asset.address}/$path",
                    query = page.orEmpty().map { (k, v) -> k to v.stringValue() },
                )
            val rows = response.array("items").map { it.jsonObject }
            require(rows.size <= 100)
            if (key == "normal") {
                native +=
                    historyParallel(rows.map { it.text("hash") }.distinct()) {
                            nativeTransfer(asset, it)
                        }
                        .filterNotNull()
            } else {
                native +=
                    historyParallel(rows) { row ->
                            val from = row.obj("from").text("hash")
                            val to = (row["to"] as? JsonObject)?.text("hash").orEmpty()
                            val outgoing = from.equals(asset.address, true)
                            if (!outgoing && !to.equals(asset.address, true))
                                throw ProviderFailure(Failure.INVALID_RESPONSE)
                            val value = row.historyAtomic("value")
                            val hash = row.text("transaction_hash")
                            val receipt =
                                rpc(asset, "eth_getTransactionReceipt", params(hash)).jsonObject
                            require(receipt.text("transactionHash").equals(hash, true))
                            if (
                                value == "0" ||
                                    row.optionalText("error") != null ||
                                    row["success"] == JsonPrimitive(false) ||
                                    receipt.text("status") != "0x1"
                            )
                                null
                            else
                                Transfer(
                                    "$hash:internal:${row.text("index")}",
                                    asset.id,
                                    Amount.display(value, 18),
                                    if (outgoing) to else from,
                                    !outgoing,
                                    TransferStatus.CONFIRMED,
                                )
                        }
                        .filterNotNull()
            }
            next[key] =
                response["next_page_params"]?.takeIf { it != JsonNull } ?: JsonPrimitive(true)
        }
        return TransactionPage(
            native.distinctBy { it.id },
            if (next.values.all { it == JsonPrimitive(true) }) null
            else
                buildJsonObject {
                        put("source", "blockscout")
                        next.forEach { (k, v) -> put(k, v) }
                    }
                    .toString(),
        )
    }

    private suspend fun indexedInternal(
        asset: Asset,
        hash: String,
        index: String,
        from: String,
        to: String,
        value: String,
        success: Boolean,
    ): Transfer? {
        if (!success) return null
        val amount = atomicInteger(value)
        if (amount == "0") return null
        val outgoing = from.equals(asset.address, true)
        if (!outgoing && !to.equals(asset.address, true)) return null
        val receipt = rpc(asset, "eth_getTransactionReceipt", params(hash)).jsonObject
        if (!receipt.text("transactionHash").equals(hash, true))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (receipt.text("status") != "0x1") return null
        return Transfer(
            "$hash:internal:$index",
            asset.id,
            Amount.display(amount, asset.decimals),
            if (outgoing) to else from,
            !outgoing,
            TransferStatus.CONFIRMED,
        )
    }

    private suspend fun hypurrHistory(asset: Asset, state: JsonObject?): TransactionPage {
        val offset = state?.text("offset")?.toInt() ?: 0
        val normalEnd = state?.optionalText("normal_end")?.toLong()
        val normalAlreadyDone = state?.get("normal_done") == JsonPrimitive(true)
        val scanned =
            if (normalEnd != null && !normalAlreadyDone)
                scanNativeBlocks(asset, buildJsonObject { put("end", normalEnd) })
            else null
        val normal =
            if (normalAlreadyDone || normalEnd != null) null
            else
                transport.json(
                    "https://trace.hypurrscan.io/api/v1/indexed/transactions",
                    buildJsonObject {
                        put("address", asset.address)
                        put("limit", 20)
                        put("offset", offset)
                        put("order", "desc")
                    },
                )
        if (normal != null && normal["success"] != JsonPrimitive(true))
            throw ProviderFailure(Failure.UNAVAILABLE)
        val rows = normal?.array("transactions") ?: JsonArray(emptyList())
        val direct =
            scanned?.transfers
                ?: historyParallel(rows.map { it.jsonObject.text("tx_hash") }.distinct()) {
                        nativeTransfer(asset, it)
                    }
                    .filterNotNull()
        // Hypurr caps `total` at 10,000, so only the page length determines completion.
        // At its maximum offset continue with an inclusive block scan, retaining all events.
        val normalDone =
            normalAlreadyDone || if (scanned != null) scanned.nextCursor == null else rows.size < 20
        val nextNormalEnd =
            if (scanned != null) opaqueCursor(scanned.nextCursor)?.optionalText("end")?.toLong()
            else if (!normalDone && offset + rows.size > 99000)
                rows.minOf { it.jsonObject.text("block_number").toLong() }
            else null
        val internal =
            if (state?.get("internal_done") == JsonPrimitive(true)) null
            else
                transport.json(
                    "https://trace.hypurrscan.io/api/v1/indexed/internal-calls",
                    buildJsonObject {
                        put("address", asset.address)
                        put("limit", 20)
                        put("pagination", "cursor")
                        put("order", "desc")
                        state?.optionalText("internal_cursor")?.let { put("cursor", it) }
                    },
                )
        if (internal != null && internal["success"] != JsonPrimitive(true))
            throw ProviderFailure(Failure.UNAVAILABLE)
        val calls =
            historyParallel(internal?.array("internal_calls").orEmpty().map { it.jsonObject }) { row
                    ->
                    val type = row.text("call_type").uppercase()
                    indexedInternal(
                        asset,
                        row.text("tx_hash"),
                        row.text("call_index"),
                        row.text("from_address"),
                        row.optionalText("to_address").orEmpty(),
                        row.text("value"),
                        row["success"] == JsonPrimitive(true) &&
                            type !in setOf("DELEGATECALL", "CALLCODE", "STATICCALL") &&
                            row.optionalText("depth") != "0",
                    )
                }
                .filterNotNull()
        val internalDone = internal == null || internal["has_more"] != JsonPrimitive(true)
        return TransactionPage(
            direct + calls,
            if (normalDone && internalDone) null
            else
                buildJsonObject {
                        put("source", "hypurr")
                        put("offset", offset + rows.size)
                        put("normal_done", normalDone)
                        nextNormalEnd?.let { put("normal_end", it) }
                        put("internal_done", internalDone)
                        internal?.optionalText("next_cursor")?.let { put("internal_cursor", it) }
                    }
                    .toString(),
        )
    }

    private suspend fun routescanHistory(asset: Asset, state: JsonObject?): TransactionPage {
        val page = state?.text("page")?.toInt() ?: 1
        require(page > 0)
        suspend fun fetch(action: String): JsonArray {
            val response =
                transport.json(
                    "https://api.routescan.io/v2/network/mainnet/evm/${EvmNetworks.chainIds.getValue(asset.coin)}/etherscan/api",
                    query =
                        listOf(
                            "module" to "account",
                            "action" to action,
                            "address" to asset.address,
                            "page" to page.toString(),
                            "offset" to "20",
                            "sort" to "desc",
                        ),
                )
            val rows =
                response["result"] as? JsonArray ?: throw ProviderFailure(Failure.UNAVAILABLE)
            if (response.text("status") != "1" && rows.isNotEmpty())
                throw ProviderFailure(Failure.INVALID_RESPONSE)
            return rows
        }
        val rows = fetch("txlist")
        val internal = fetch("txlistinternal")
        val direct =
            historyParallel(rows.map { it.jsonObject.text("hash") }.distinct()) {
                    nativeTransfer(asset, it)
                }
                .filterNotNull()
        val calls =
            historyParallel(internal.map { it.jsonObject }) { row ->
                    indexedInternal(
                        asset,
                        row.text("hash"),
                        row.text("traceId"),
                        row.text("from"),
                        row.optionalText("to").orEmpty(),
                        row.text("value"),
                        row.text("isError") == "0" &&
                            row.optionalText("type")?.lowercase() !in
                                setOf("delegatecall", "callcode", "staticcall"),
                    )
                }
                .filterNotNull()
        return TransactionPage(
            direct + calls,
            if (rows.size == 20 || internal.size == 20)
                buildJsonObject {
                        put("source", "routescan")
                        put("page", page + 1)
                    }
                    .toString()
            else null,
        )
    }

    private suspend fun airlockNativeHistory(asset: Asset): TransactionPage {
        val backend = asset.copy(coin = PublicNetworks.get(asset.coin).hardwareCoin)
        val rows =
            api.history(backend, limit = 100) as? JsonArray
                ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
        require(rows.size <= 100)
        val hashes = rows.map { hash(it.jsonObject) }.distinct()
        val transfers = historyParallel(hashes) { nativeTransfer(asset, it) }.filterNotNull()
        val blocks =
            historyParallel(hashes) {
                    rpc(asset, "eth_getTransactionByHash", params(it))
                        .jsonObject
                        .text("blockNumber")
                }
                .map { EvmEncoding.decimal(it).toLong() }
        // The legacy index has no cursor; continue backwards on chain instead of claiming
        // completeness.
        val end =
            blocks.minOrNull()?.minus(1)
                ?: EvmEncoding.decimal(rpc(asset, "eth_blockNumber", params()).stringValue())
                    .toLong()
        return TransactionPage(
            transfers,
            buildJsonObject {
                    put("source", "rpc")
                    put("end", end.coerceAtLeast(0))
                }
                .toString(),
        )
    }

    private suspend fun scanNativeBlocks(asset: Asset, state: JsonObject?): TransactionPage {
        val end =
            state?.text("end")?.toLong()
                ?: EvmEncoding.decimal(rpc(asset, "eth_blockNumber", params()).stringValue())
                    .toLong()
        require(end >= 0)
        val from = (end - 19).coerceAtLeast(0)
        val blocks =
            historyParallel((from..end).toList().reversed()) { height ->
                rpc(
                        asset,
                        "eth_getBlockByNumber",
                        buildJsonArray {
                            add(EvmEncoding.hex(height.toString()))
                            add(true)
                        },
                    )
                    .jsonObject
            }
        val hashes =
            blocks
                .flatMap { block ->
                    block
                        .array("transactions")
                        .map { it.jsonObject }
                        .filter {
                            it.text("from").equals(asset.address, true) ||
                                it.optionalText("to").equals(asset.address, true)
                        }
                        .map { it.text("hash") }
                }
                .distinct()
        val transfers = historyParallel(hashes) { nativeTransfer(asset, it) }.filterNotNull()
        return TransactionPage(
            transfers,
            if (from > 0)
                buildJsonObject {
                        put("source", "rpc")
                        put("end", from - 1)
                    }
                    .toString()
            else null,
        )
    }

    private suspend fun verifyChain(asset: Asset) {
        val chain = EvmEncoding.decimal(rpc(asset, "eth_chainId", params()).stringValue())
        if (chain != EvmNetworks.chainIds.getValue(asset.coin).toString())
            throw ProviderFailure(Failure.WRONG_CHAIN)
    }

    private fun endpoint(asset: Asset) =
        when (asset.coin) {
            "polygon" -> "https://polygon-bor-rpc.publicnode.com"
            "bsc" -> "https://bsc-rpc.publicnode.com"
            "avalanche" -> "https://avalanche-c-chain-rpc.publicnode.com"
            "base" -> "https://base-rpc.publicnode.com"
            else -> EvmNetworks.rpcUrls.getValue(asset.coin)
        }

    private suspend fun rpc(asset: Asset, method: String, args: JsonArray) =
        transport.rpc(endpoint(asset), method, args)

    private fun hash(row: JsonObject): String =
        row["txid"]?.stringValue()?.lowercase()?.takeIf { it.matches(Regex("0x[0-9a-f]{64}")) }
            ?: throw ProviderFailure(Failure.INVALID_RESPONSE)

    private suspend fun tokenHistory(asset: Asset, cursor: String?): TransactionPage {
        requireInput(EvmNetworks.supportsPayment(asset), InputError.NETWORK_UNSUPPORTED)
        val owner = EvmEncoding.address(asset.address)
        verifyChain(asset)
        val end =
            if (cursor == null) {
                EvmEncoding.decimal(rpc(asset, "eth_blockNumber", params()).stringValue()).toLong()
            } else {
                requireInput(cursor.matches(Regex("[0-9]{1,18}")), InputError.INVALID_QUOTE)
                cursor.toLong()
            }
        var to = end
        val rows = mutableListOf<JsonObject>()
        // Bound work per gesture. A cursor explicitly exposes older, not-yet-scanned blocks.
        for (window in 0 until 3) {
            val range = if (asset.coin == "hyperevm") 1000 else 10000
            val from = (to - range + 1).coerceAtLeast(0)
            val topic = "0x" + owner.drop(2).padStart(64, '0')
            val outgoing =
                logs(
                    asset,
                    from,
                    to,
                    buildJsonArray {
                        add(TRANSFER_TOPIC)
                        add(topic)
                    },
                )
            val incoming =
                logs(
                    asset,
                    from,
                    to,
                    buildJsonArray {
                        add(TRANSFER_TOPIC)
                        add(JsonNull)
                        add(topic)
                    },
                )
            rows += outgoing + incoming
            to = from - 1
            if (rows.isNotEmpty() || to < 0) break
        }
        val transfers =
            rows
                .distinctBy { it.getValue("transactionHash") to it.getValue("logIndex") }
                .sortedWith(
                    compareByDescending<JsonObject> { hexLong(it, "blockNumber") }
                        .thenByDescending { hexLong(it, "logIndex") }
                )
                .mapNotNull { tokenTransfer(asset, it) }
        return TransactionPage(transfers, to.takeIf { it >= 0 }?.toString())
    }

    private suspend fun logs(
        asset: Asset,
        from: Long,
        to: Long,
        topics: JsonArray,
    ): List<JsonObject> {
        val filter = buildJsonObject {
            put("address", asset.contract)
            put("fromBlock", EvmEncoding.hex(from.toString()))
            put("toBlock", EvmEncoding.hex(to.toString()))
            put("topics", topics)
        }
        val rows =
            rpc(asset, "eth_getLogs", buildJsonArray { add(filter) }) as? JsonArray
                ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (rows.size > 10000) throw ProviderFailure(Failure.INVALID_RESPONSE)
        return rows.map { element ->
            val row = element as? JsonObject ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
            if (hexLong(row, "blockNumber") !in from..to)
                throw ProviderFailure(Failure.INVALID_RESPONSE)
            row
        }
    }

    private fun tokenTransfer(asset: Asset, row: JsonObject): Transfer? {
        if (!row.getValue("address").stringValue().equals(asset.contract, true))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (row["removed"] == JsonPrimitive(true)) return null
        val topics = row["topics"] as? JsonArray ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (topics.size != 3 || topics[0] != JsonPrimitive(TRANSFER_TOPIC))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        fun address(index: Int): String {
            val topic = topics[index].stringValue()
            if (!topic.matches(Regex("0x0{24}[0-9a-fA-F]{40}")))
                throw ProviderFailure(Failure.INVALID_RESPONSE)
            return "0x" + topic.takeLast(40)
        }
        val from = address(1)
        val to = address(2)
        val outgoing = from.equals(asset.address, true)
        val incoming = to.equals(asset.address, true)
        if (!outgoing && !incoming) throw ProviderFailure(Failure.INVALID_RESPONSE)
        val data = row.getValue("data").stringValue()
        if (!data.matches(Regex("0x[0-9a-fA-F]{64}")))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        val amount = EvmEncoding.decimal(data)
        if (amount == "0") return null
        val txid = row.getValue("transactionHash").stringValue().lowercase()
        if (!txid.matches(Regex("0x[0-9a-f]{64}"))) throw ProviderFailure(Failure.INVALID_RESPONSE)
        return Transfer(
            "$txid:${hexLong(row, "logIndex")}",
            asset.id,
            Amount.display(amount, asset.decimals),
            if (outgoing) to else from,
            incoming = !outgoing,
            status = TransferStatus.CONFIRMED,
        )
    }

    private suspend fun nativeTransfer(asset: Asset, txid: String): Transfer? {
        val row =
            rpc(asset, "eth_getTransactionByHash", params(txid)) as? JsonObject
                ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (!row.getValue("hash").stringValue().equals(txid, true))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        val from = row.getValue("from").stringValue()
        val to = (row["to"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val outgoing = from.equals(asset.address, true)
        if (!outgoing && !to.equals(asset.address, true)) return null
        val value = EvmEncoding.decimal(row.getValue("value").stringValue())
        if (value == "0") return null
        val receipt = rpc(asset, "eth_getTransactionReceipt", params(txid))
        val status =
            if (receipt == JsonNull) TransferStatus.SUBMITTED
            else {
                val result = receipt.jsonObject
                if (!result.getValue("transactionHash").stringValue().equals(txid, true))
                    throw ProviderFailure(Failure.INVALID_RESPONSE)
                when (result.getValue("status").stringValue()) {
                    "0x1" -> TransferStatus.CONFIRMED
                    "0x0" -> TransferStatus.FAILED
                    else -> throw ProviderFailure(Failure.INVALID_RESPONSE)
                }
            }
        return Transfer(
            txid,
            asset.id,
            Amount.display(value, asset.decimals),
            if (outgoing) to else from,
            !outgoing,
            status,
        )
    }

    private fun hexLong(row: JsonObject, key: String) =
        EvmEncoding.decimal(row.getValue(key).stringValue()).toLong()

    companion object {
        const val TRANSFER_TOPIC =
            "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef"
    }
}
