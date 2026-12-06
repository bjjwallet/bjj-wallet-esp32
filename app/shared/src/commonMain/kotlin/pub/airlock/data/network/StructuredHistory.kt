package pub.airlock.data.network

import kotlinx.serialization.json.*
import pub.airlock.domain.*

internal class StructuredHistory(private val http: HistoryTransport) {
    suspend fun stellar(asset: Asset, cursor: String?): TransactionPage {
        val response =
            http.json(
                "https://horizon.stellar.org/accounts/${asset.address}/effects",
                query =
                    buildList {
                        add("limit" to "20")
                        add("order" to "desc")
                        cursor?.let { add("cursor" to it) }
                    },
            )
        val records = response.obj("_embedded").array("records").map { it.jsonObject }
        val relevant =
            records.filter { row ->
                val type = row.text("type")
                val native = row.optionalText("asset_type") == "native" || type == "account_created"
                val matches =
                    if (asset.contract.isEmpty()) native
                    else
                        "${row.optionalText("asset_code")}:${row.optionalText("asset_issuer")}" ==
                            asset.contract
                matches &&
                    type in setOf("account_credited", "account_debited", "account_created") &&
                    row.text("account") == asset.address
            }
        val transfers =
            historyParallel(relevant) { row ->
                    val operation = row.text("paging_token").substringBefore('-')
                    require(operation.matches(Regex("[0-9]{1,30}")))
                    val info = http.json("https://horizon.stellar.org/operations/$operation")
                    val amount =
                        LedgerAmount.decimal(
                            row.optionalText("amount") ?: row.text("starting_balance")
                        )
                    requireInput(
                        !amount.startsWith('-') && amount.substringAfter('.', "").length <= 7,
                        InputError.PUBLIC_DATA_INVALID,
                    )
                    Transfer(
                        "${info.text("transaction_hash")}:${row.text("id")}",
                        asset.id,
                        amount,
                        info.optionalText("from")?.takeIf { it != asset.address }
                            ?: info.optionalText("to")
                            ?: asset.address,
                        row.text("type") != "account_debited",
                        TransferStatus.CONFIRMED,
                    )
                }
                .filter { it.amount != "0" }
        return TransactionPage(
            transfers,
            records.lastOrNull()?.text("paging_token")?.takeIf { records.size == 20 },
        )
    }

    suspend fun cardano(asset: Asset, cursor: String?): TransactionPage {
        val offset = pageOffset(cursor)
        val body = buildJsonObject { put("_addresses", buildJsonArray { add(asset.address) }) }
        val index =
            readArray(
                "https://api.koios.rest/api/v1/address_txs?order=block_height.desc,tx_hash.desc&limit=20&offset=$offset",
                body,
            )
        val ids = index.map { it.jsonObject.text("tx_hash") }.distinct()
        if (ids.isEmpty()) return TransactionPage(emptyList(), null)
        val details =
            readArray(
                    "https://api.koios.rest/api/v1/tx_utxos",
                    buildJsonObject { put("_tx_hashes", JsonArray(ids.map(::JsonPrimitive))) },
                )
                .associateBy { it.jsonObject.text("tx_hash") }
        val info =
            readArray(
                    "https://api.koios.rest/api/v1/tx_info",
                    buildJsonObject { put("_tx_hashes", JsonArray(ids.map(::JsonPrimitive))) },
                )
                .associate { it.jsonObject.text("tx_hash") to it.jsonObject }
        val transfers =
            ids.mapNotNull { id ->
                val row = details[id]?.jsonObject ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
                val inputs = row.array("inputs").map { it.jsonObject }
                val outputs = row.array("outputs").map { it.jsonObject }
                fun owns(utxo: JsonObject) =
                    utxo.obj("payment_addr").text("bech32") == asset.address
                fun quantity(utxo: JsonObject): String =
                    if (asset.contract.isEmpty()) utxo.historyAtomic("value")
                    else
                        utxo
                            .array("asset_list")
                            .map { it.jsonObject }
                            .filter {
                                it.text("policy_id") + it.text("asset_name") == asset.contract
                            }
                            .fold("0") { sum, token ->
                                Amount.add(sum, token.historyAtomic("quantity"))
                            }
                val ownInputs = inputs.filter(::owns)
                val ownOutputs = outputs.filter(::owns)
                val before = sumAtomic(ownInputs, ::quantity)
                var after = sumAtomic(ownOutputs, ::quantity)
                if (
                    asset.contract.isEmpty() &&
                        ownInputs.isNotEmpty() &&
                        ownInputs.size == inputs.size
                ) {
                    after =
                        Amount.add(
                            after,
                            info[id]?.historyAtomic("fee")
                                ?: throw ProviderFailure(Failure.INVALID_RESPONSE),
                        )
                }
                netTransfer(
                    asset,
                    id,
                    Amount.display(before, asset.decimals),
                    LedgerAmount.fromAtomic(after, asset.decimals),
                    (if (ownInputs.isNotEmpty()) outputs.firstOrNull { !owns(it) }
                        else inputs.firstOrNull())
                        ?.obj("payment_addr")
                        ?.text("bech32") ?: asset.address,
                )
            }
        return TransactionPage(transfers, if (index.size == 20) (offset + 20).toString() else null)
    }

    suspend fun sui(asset: Asset, cursor: String?): TransactionPage {
        val query =
            "query(\$owner:SuiAddress!,\$before:String){transactions(last:20,before:\$before,filter:{affectedAddress:\$owner}){pageInfo{hasPreviousPage startCursor} nodes{digest sender{address} gasInput{gasSponsor{address}} effects{status gasEffects{gasSummary{computationCost storageCost storageRebate}} balanceChanges(first:50){pageInfo{hasNextPage endCursor} nodes{amount coinType{repr} owner{address}}}}}}}"
        val data =
            gql(
                query,
                buildJsonObject {
                    put("owner", asset.address)
                    put("before", cursor?.let(::JsonPrimitive) ?: JsonNull)
                },
            )
        val connection = data.obj("transactions")
        val type = canonicalType(asset.contract.ifEmpty { "0x2::sui::SUI" })
        val transfers =
            historyParallel(connection.array("nodes").reversed()) { element ->
                    val tx = element.jsonObject
                    var changes = tx.obj("effects").obj("balanceChanges")
                    val rows = mutableListOf<JsonObject>()
                    while (true) {
                        rows += changes.array("nodes").map { it.jsonObject }
                        if (changes.obj("pageInfo")["hasNextPage"] != JsonPrimitive(true)) break
                        require(rows.size < 10000)
                        changes =
                            gql(
                                    "query(\$id:String!,\$after:String!){transaction(digest:\$id){effects{balanceChanges(first:50,after:\$after){pageInfo{hasNextPage endCursor} nodes{amount coinType{repr} owner{address}}}}}}",
                                    buildJsonObject {
                                        put("id", tx.text("digest"))
                                        put("after", changes.obj("pageInfo").text("endCursor"))
                                    },
                                )
                                .obj("transaction")
                                .obj("effects")
                                .obj("balanceChanges")
                    }
                    val ours =
                        rows.filter {
                            canonicalType(it.obj("coinType").text("repr")) == type &&
                                it.obj("owner").text("address").equals(asset.address, true)
                        }
                    var before = "0"
                    var after = "0"
                    for (change in ours) {
                        val raw = change.text("amount")
                        val amount = atomicInteger(raw.removePrefix("-"))
                        if (raw.startsWith('-')) before = Amount.add(before, amount)
                        else after = Amount.add(after, amount)
                    }
                    if (asset.contract.isEmpty()) {
                        val gas = tx.obj("effects").obj("gasEffects")
                        val sponsor =
                            (tx["gasInput"] as? JsonObject)?.get("gasSponsor") as? JsonObject
                        val gasOwner =
                            sponsor?.optionalText("address")
                                ?: (tx["sender"] as? JsonObject)?.optionalText("address")
                                ?: ((gas["gasObject"] as? JsonObject)?.get("owner") as? JsonObject)
                                    ?.get("address")
                                    ?.jsonObject
                                    ?.optionalText("address")
                        if (gasOwner?.equals(asset.address, true) == true) {
                            val summary = gas.obj("gasSummary")
                            after =
                                LedgerAmount.sum(
                                    listOf(
                                        after,
                                        summary.historyAtomic("computationCost"),
                                        summary.historyAtomic("storageCost"),
                                        "-" + summary.historyAtomic("storageRebate"),
                                    )
                                )
                        }
                    }
                    netTransfer(
                        asset,
                        tx.text("digest"),
                        Amount.display(before, asset.decimals),
                        LedgerAmount.fromAtomic(after, asset.decimals),
                        status =
                            if (tx.obj("effects").text("status") == "SUCCESS")
                                TransferStatus.CONFIRMED
                            else TransferStatus.FAILED,
                    )
                }
                .filterNotNull()
        val page = connection.obj("pageInfo")
        return TransactionPage(
            transfers,
            if (page["hasPreviousPage"] == JsonPrimitive(true)) page.text("startCursor") else null,
        )
    }

    private suspend fun readArray(url: String, body: JsonObject) =
        Json.parseToJsonElement(http.explorer(url, body.toString(), jsonBody = true)) as? JsonArray
            ?: throw ProviderFailure(Failure.INVALID_RESPONSE)

    private suspend fun gql(query: String, variables: JsonObject): JsonObject {
        val response =
            http.json(
                "https://graphql.mainnet.sui.io/graphql",
                buildJsonObject {
                    put("query", query)
                    put("variables", variables)
                },
            )
        if (response["errors"] != null) throw ProviderFailure(Failure.INVALID_RESPONSE)
        return response.obj("data")
    }
}
