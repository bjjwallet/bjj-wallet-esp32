package pub.airlock.data.network

import fr.acinq.bitcoin.Base58Check
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*
import pub.airlock.data.network.EvmEncoding.hex
import pub.airlock.domain.*

internal class LedgerHistory(private val http: HistoryTransport) {
    suspend fun xrp(asset: Asset, cursor: String?): TransactionPage {
        val query = buildJsonObject {
            put("account", asset.address)
            put("ledger_index_min", -1)
            put("ledger_index_max", -1)
            put("forward", false)
            put("limit", 20)
            opaqueCursor(cursor)?.let { put("marker", it) }
        }
        val result =
            http
                .json(
                    "https://xrplcluster.com",
                    buildJsonObject {
                        put("method", "account_tx")
                        put("params", buildJsonArray { add(query) })
                    },
                )
                .obj("result")
        if (result["error"] != null) throw ProviderFailure(Failure.INVALID_RESPONSE)
        require(result.text("account") == asset.address)
        val transfers =
            result.array("transactions").mapNotNull { item ->
                val row = item.jsonObject
                if (row["validated"] != JsonPrimitive(true))
                    throw ProviderFailure(Failure.INVALID_RESPONSE)
                val tx =
                    (row["tx"] ?: row["tx_json"])?.jsonObject
                        ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
                val meta = row.obj("meta")
                val changes = mutableListOf<Pair<String, String>>()
                for (node in meta.array("AffectedNodes")) {
                    val wrapper = node.jsonObject
                    val entry =
                        (wrapper["ModifiedNode"]
                                ?: wrapper["CreatedNode"]
                                ?: wrapper["DeletedNode"])
                            ?.jsonObject ?: continue
                    val final = (entry["FinalFields"] ?: entry["NewFields"])?.jsonObject ?: continue
                    val previous = (entry["PreviousFields"] as? JsonObject).orEmpty()
                    if (
                        asset.contract.isEmpty() &&
                            entry.text("LedgerEntryType") == "AccountRoot" &&
                            final.optionalText("Account") == asset.address
                    ) {
                        val after =
                            if (wrapper["DeletedNode"] != null) "0"
                            else final.historyAtomic("Balance")
                        val before =
                            (previous["Balance"] as? JsonPrimitive)?.content
                                ?: if (wrapper["CreatedNode"] != null) "0" else after
                        val adjusted =
                            if (tx.optionalText("Account") == asset.address)
                                Amount.add(after, tx.historyAtomic("Fee"))
                            else after
                        changes +=
                            Amount.display(atomicInteger(before), 6) to Amount.display(adjusted, 6)
                    } else if (
                        asset.contract.isNotEmpty() &&
                            entry.text("LedgerEntryType") == "RippleState"
                    ) {
                        val currency = asset.contract.substringBefore('.')
                        val issuer = asset.contract.substringAfter('.')
                        val balance = final.obj("Balance")
                        if (!balance.text("currency").equals(currency, true)) continue
                        val low = final.obj("LowLimit").text("issuer")
                        val high = final.obj("HighLimit").text("issuer")
                        if (
                            !((low == asset.address && high == issuer) ||
                                (high == asset.address && low == issuer))
                        )
                            continue
                        fun sign(value: String) =
                            if (low == asset.address) value
                            else if (value.startsWith('-')) value.drop(1) else "-$value"
                        val after =
                            if (wrapper["DeletedNode"] != null) "0" else sign(balance.text("value"))
                        val before =
                            (previous["Balance"] as? JsonObject)?.text("value")?.let(::sign)
                                ?: if (wrapper["CreatedNode"] != null) "0" else after
                        changes += before to after
                    }
                }
                val before = LedgerAmount.sum(changes.map { it.first })
                val after = LedgerAmount.sum(changes.map { it.second })
                val id = tx.optionalText("hash") ?: row.text("hash")
                netTransfer(
                    asset,
                    id.lowercase(),
                    before,
                    after,
                    if (tx.optionalText("Account") == asset.address)
                        tx.optionalText("Destination") ?: asset.address
                    else tx.optionalText("Account") ?: asset.address,
                    if (meta.text("TransactionResult") == "tesSUCCESS") TransferStatus.CONFIRMED
                    else TransferStatus.FAILED,
                )
            }
        return TransactionPage(transfers, result["marker"]?.takeIf { it != JsonNull }?.toString())
    }

    suspend fun tron(asset: Asset, cursor: String?): TransactionPage {
        requireInput(cursor == null || cursor.length <= 4096, InputError.INVALID_QUOTE)
        val token = asset.contract.isNotEmpty()
        val state = if (!token && cursor?.startsWith('{') == true) opaqueCursor(cursor) else null
        val normalCursor =
            if (token) cursor
            else state?.optionalText("normal_cursor") ?: cursor?.takeIf { !it.startsWith('{') }
        val response =
            if (state?.get("normal_done") == JsonPrimitive(true)) null
            else
                http.json(
                    "https://api.trongrid.io/v1/accounts/${asset.address}/transactions" +
                        if (token) "/trc20" else "",
                    query =
                        buildList {
                            add("limit" to "20")
                            add("only_confirmed" to "true")
                            add("order_by" to "block_timestamp,desc")
                            if (token) add("contract_address" to asset.contract)
                            normalCursor?.let { add("fingerprint" to it) }
                        },
                )
        if (response != null && response["success"] != JsonPrimitive(true))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        val rows = response?.array("data").orEmpty().map { it.jsonObject }
        val transfers =
            rows.flatMap { row ->
                if (token) {
                    val info = row.obj("token_info")
                    if (
                        info.text("address") != asset.contract ||
                            info.text("decimals").toInt() != asset.decimals
                    )
                        throw ProviderFailure(Failure.INVALID_RESPONSE)
                    emptyList<Transfer>()
                } else
                    row.obj("raw_data").array("contract").mapIndexedNotNull { index, value ->
                        val contract = value.jsonObject
                        val data = contract.obj("parameter").obj("value")
                        val type = contract.text("type")
                        if (type !in setOf("TransferContract", "TriggerSmartContract"))
                            return@mapIndexedNotNull null
                        val from = tronAddress(data.text("owner_address"))
                        val to =
                            tronAddress(
                                data.text(
                                    if (type == "TransferContract") "to_address"
                                    else "contract_address"
                                )
                            )
                        if (from != asset.address && to != asset.address)
                            return@mapIndexedNotNull null
                        val raw =
                            data.optionalText(
                                if (type == "TransferContract") "amount" else "call_value"
                            ) ?: "0"
                        val amount = Amount.display(atomicInteger(raw), 6)
                        if (amount == "0") return@mapIndexedNotNull null
                        val success =
                            row.array("ret").all { it.jsonObject.text("contractRet") == "SUCCESS" }
                        Transfer(
                            "${row.text("txID")}:$index",
                            asset.id,
                            amount,
                            if (from == asset.address) to else from,
                            from != asset.address,
                            if (success) TransferStatus.CONFIRMED else TransferStatus.FAILED,
                        )
                    }
            }
        val verifiedTokens =
            if (!token) emptyList()
            else
                historyParallel(rows.map { it.text("transaction_id") }.distinct()) { hash ->
                        val receipt =
                            http.json(
                                "https://api.trongrid.io/walletsolidity/gettransactioninfobyid",
                                buildJsonObject { put("value", hash) },
                            )
                        if (receipt.text("id") != hash)
                            throw ProviderFailure(Failure.INVALID_RESPONSE)
                        val contract = Base58Check.decode(asset.contract).second.hex()
                        val owner = Base58Check.decode(asset.address).second.hex()
                        (receipt["log"] as? JsonArray).orEmpty().mapIndexedNotNull { index, element
                            ->
                            val log = element.jsonObject
                            if (!log.text("address").equals(contract, true))
                                return@mapIndexedNotNull null
                            val topics = log.array("topics")
                            if (
                                topics.size != 3 ||
                                    !topics[0]
                                        .stringValue()
                                        .equals(
                                            PublicTransactionHistory.TRANSFER_TOPIC.drop(2),
                                            true,
                                        )
                            )
                                return@mapIndexedNotNull null
                            val from = topics[1].stringValue().takeLast(40)
                            val to = topics[2].stringValue().takeLast(40)
                            if (!from.equals(owner, true) && !to.equals(owner, true))
                                return@mapIndexedNotNull null
                            val amount =
                                Amount.display(
                                    EvmEncoding.decimal("0x" + log.text("data")),
                                    asset.decimals,
                                )
                            if (amount == "0") return@mapIndexedNotNull null
                            val outgoing = from.equals(owner, true)
                            Transfer(
                                "$hash:$index",
                                asset.id,
                                amount,
                                tronAddress("41" + (if (outgoing) to else from)),
                                !outgoing,
                                TransferStatus.CONFIRMED,
                            )
                        }
                    }
                    .flatten()
        val normalNext = response?.obj("meta")?.optionalText("fingerprint")
        if (token)
            return TransactionPage((transfers + verifiedTokens).distinctBy { it.id }, normalNext)
        val offset = state?.optionalText("internal_offset")?.toInt() ?: 0
        val end = state?.optionalText("internal_end")
        val internal =
            if (state?.get("internal_done") == JsonPrimitive(true)) null
            else
                http.json(
                    "https://apilist.tronscanapi.com/api/internal-transaction",
                    query =
                        buildList {
                            add("address" to asset.address)
                            add("start" to offset.toString())
                            add("limit" to "20")
                            add("confirm" to "0")
                            add("ret" to "SUCCESS")
                            end?.let { add("end_timestamp" to it) }
                        },
                )
        val indexed = internal?.array("data").orEmpty().map { it.jsonObject }
        val decoded =
            historyParallel(indexed.map { it.text("hash") }.distinct()) { hash ->
                    val receipt =
                        http.json(
                            "https://api.trongrid.io/walletsolidity/gettransactioninfobyid",
                            buildJsonObject { put("value", hash) },
                        )
                    if (receipt.text("id") != hash) throw ProviderFailure(Failure.INVALID_RESPONSE)
                    (receipt["internal_transactions"] as? JsonArray).orEmpty().mapIndexedNotNull {
                        index,
                        element ->
                        val row = element.jsonObject
                        if (row["rejected"] == JsonPrimitive(true)) return@mapIndexedNotNull null
                        val from = tronAddress(row.text("caller_address"))
                        val to = tronAddress(row.text("transferTo_address"))
                        if (from != asset.address && to != asset.address)
                            return@mapIndexedNotNull null
                        val quantity =
                            (row["callValueInfo"] as? JsonArray)
                                .orEmpty()
                                .map { it.jsonObject }
                                .filter {
                                    it.optionalText("tokenId").orEmpty() in
                                        setOf("", "0", "_", "TRX")
                                }
                                .fold("0") { sum, value ->
                                    Amount.add(sum, value.historyAtomic("callValue"))
                                }
                        if (quantity == "0") return@mapIndexedNotNull null
                        Transfer(
                            "$hash:internal:$index",
                            asset.id,
                            Amount.display(quantity, 6),
                            if (from == asset.address) to else from,
                            from != asset.address,
                            TransferStatus.CONFIRMED,
                        )
                    }
                }
                .flatten()
        val internalDone = internal == null || indexed.size < 20
        val normalDone = normalNext == null
        val nextOffset = offset + indexed.size
        val lastTime = indexed.lastOrNull()?.optionalText("timestamp")
        return TransactionPage(
            (transfers + decoded).distinctBy { it.id },
            if (normalDone && internalDone) null
            else
                buildJsonObject {
                        put("normal_done", normalDone)
                        normalNext?.let { put("normal_cursor", it) }
                        put("internal_done", internalDone)
                        if (nextOffset >= 9980 && lastTime != null) {
                            require(lastTime != end) {
                                "Internal index timestamp window cannot advance"
                            }
                            put("internal_offset", 0)
                            put("internal_end", lastTime)
                        } else {
                            put("internal_offset", nextOffset)
                            end?.let { put("internal_end", it) }
                        }
                    }
                    .toString(),
        )
    }

    suspend fun ton(asset: Asset, cursor: String?): TransactionPage {
        val offset = pageOffset(cursor)
        val token = asset.contract.isNotEmpty()
        val owner = TonPayment.canonicalAddress(asset.address)
        val response =
            http.json(
                "https://toncenter.com/api/v3/" + if (token) "jetton/transfers" else "transactions",
                query =
                    buildList {
                        add((if (token) "owner_address" else "account") to asset.address)
                        if (token) add("jetton_master" to asset.contract)
                        add("limit" to "20")
                        add("offset" to offset.toString())
                        add("sort" to "desc")
                    },
            )
        val rows =
            response.array(if (token) "jetton_transfers" else "transactions").map { it.jsonObject }
        val transfers =
            rows
                .flatMap { row ->
                    val failed =
                        if (token) row["transaction_aborted"] == JsonPrimitive(true)
                        else row.obj("description")["aborted"] == JsonPrimitive(true)
                    val status = if (failed) TransferStatus.FAILED else TransferStatus.CONFIRMED
                    if (token) {
                        if (
                            TonPayment.canonicalAddress(row.text("jetton_master")) !=
                                TonPayment.canonicalAddress(asset.contract)
                        )
                            throw ProviderFailure(Failure.INVALID_RESPONSE)
                        val from = TonPayment.canonicalAddress(row.text("source"))
                        val to = TonPayment.canonicalAddress(row.text("destination"))
                        if (from != owner && to != owner)
                            throw ProviderFailure(Failure.INVALID_RESPONSE)
                        listOf(
                            Transfer(
                                "${tonHash(row.text("transaction_hash"))}:${row.text("transaction_lt")}",
                                asset.id,
                                Amount.display(row.historyAtomic("amount"), asset.decimals),
                                if (from == owner) row.text("destination") else row.text("source"),
                                from != owner,
                                status,
                            )
                        )
                    } else {
                        if (TonPayment.canonicalAddress(row.text("account")) != owner)
                            throw ProviderFailure(Failure.INVALID_RESPONSE)
                        val hash = tonHash(row.text("hash"))
                        val messages = mutableListOf<Transfer>()
                        val incoming = row["in_msg"] as? JsonObject
                        if (
                            incoming != null &&
                                incoming.optionalText("source") != null &&
                                incoming.optionalText("value") != null
                        ) {
                            messages +=
                                Transfer(
                                    "$hash:in",
                                    asset.id,
                                    Amount.display(incoming.historyAtomic("value"), 9),
                                    incoming.text("source"),
                                    true,
                                    status,
                                )
                        }
                        row.array("out_msgs").forEachIndexed { index, element ->
                            val msg = element.jsonObject
                            if (
                                msg.optionalText("destination") != null &&
                                    msg.optionalText("value") != null
                            )
                                messages +=
                                    Transfer(
                                        "$hash:out:$index",
                                        asset.id,
                                        Amount.display(msg.historyAtomic("value"), 9),
                                        msg.text("destination"),
                                        false,
                                        status,
                                    )
                        }
                        messages
                    }
                }
                .filter { it.amount != "0" }
        return TransactionPage(transfers, if (rows.size == 20) (offset + 20).toString() else null)
    }

    private fun tronAddress(value: String): String {
        if (value.startsWith('T')) return value
        val bytes = EvmEncoding.bytes("0x" + if (value.length == 40) "41$value" else value)
        require(bytes.size == 21 && bytes[0] == 0x41.toByte())
        return Base58Check.encode(bytes[0], bytes.copyOfRange(1, bytes.size))
    }

    private fun tonHash(value: String): String {
        val bytes = Base64.Default.decode(value)
        require(bytes.size == 32)
        return bytes.hex()
    }
}
