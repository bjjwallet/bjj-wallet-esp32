package pub.airlock.data.network

import kotlinx.serialization.json.*
import pub.airlock.data.network.EvmEncoding.hex
import pub.airlock.domain.*

/** Atomic input/output values; address summaries and fiat/decimal amounts are never used. */
internal class UtxoHistory(private val http: HistoryTransport) {
    suspend fun history(asset: Asset, cursor: String?): TransactionPage {
        requireInput(
            asset.coin in UtxoNetworks.supported && asset.contract.isEmpty(),
            InputError.NETWORK_UNSUPPORTED,
        )
        val network = if (asset.coin == "bitcoincash") "bitcoin-cash" else asset.coin
        val script = UtxoStrategy.script(asset.coin, asset.address).hex()
        val offset = pageOffset(cursor)
        val base = "https://api.blockchair.com/$network"
        val response =
            checked(
                http.json(
                    "$base/dashboards/address/${asset.address}",
                    query = listOf("limit" to "20", "offset" to offset.toString()),
                )
            )
        val entry =
            response.values.singleOrNull()?.jsonObject
                ?: throw ProviderFailure(Failure.INVALID_RESPONSE)
        if (!entry.obj("address").text("script_hex").equals(script, true))
            throw ProviderFailure(Failure.INVALID_RESPONSE)
        val ids = entry.array("transactions").map { it.stringValue() }
        require(ids.size <= 20 && ids.all { it.matches(Regex("[0-9a-f]{64}")) })
        val transfers =
            historyParallel(ids) { id ->
                    val details =
                        checked(http.json("$base/dashboards/transaction/$id"))
                            .getValue(id)
                            .jsonObject
                    val tx = details.obj("transaction")
                    if (tx.text("hash") != id) throw ProviderFailure(Failure.INVALID_RESPONSE)
                    val inputs = details.array("inputs").map { it.jsonObject }
                    val outputs = details.array("outputs").map { it.jsonObject }
                    fun ours(row: JsonObject) =
                        row.optionalText("script_hex")?.equals(script, true) == true
                    val ownInputs = inputs.filter(::ours)
                    val ownOutputs = outputs.filter(::ours)
                    val before = sumAtomic(ownInputs) { it.historyAtomic("value") }
                    var after = sumAtomic(ownOutputs) { it.historyAtomic("value") }
                    if (ownInputs.isNotEmpty() && ownInputs.size == inputs.size)
                        after = Amount.add(after, tx.historyAtomic("fee"))
                    val block = tx.text("block_id").toLong()
                    netTransfer(
                        asset,
                        id,
                        Amount.display(before, asset.decimals),
                        Amount.display(after, asset.decimals),
                        (if (ownInputs.isNotEmpty()) outputs.firstOrNull { !ours(it) }
                            else inputs.firstOrNull())
                            ?.optionalText("recipient") ?: asset.address,
                        if (block >= 0) TransferStatus.CONFIRMED else TransferStatus.SUBMITTED,
                    )
                }
                .filterNotNull()
        val total = entry.obj("address").text("transaction_count").toLong()
        return TransactionPage(
            transfers,
            if (offset + ids.size < total && ids.isNotEmpty()) (offset + ids.size).toString()
            else null,
        )
    }

    private fun checked(response: JsonObject): JsonObject {
        if (response.obj("context").text("code") != "200")
            throw ProviderFailure(Failure.UNAVAILABLE)
        return response.obj("data")
    }
}
