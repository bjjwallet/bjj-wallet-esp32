package pub.airlock.data.network

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import pub.airlock.domain.*

internal fun JsonObject.text(key: String): String =
    get(key)?.stringValue() ?: throw ProviderFailure(Failure.INVALID_RESPONSE)

internal fun JsonObject.array(key: String): JsonArray =
    get(key) as? JsonArray ?: throw ProviderFailure(Failure.INVALID_RESPONSE)

internal fun JsonObject.obj(key: String): JsonObject =
    get(key) as? JsonObject ?: throw ProviderFailure(Failure.INVALID_RESPONSE)

internal fun JsonObject.optionalText(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull

internal fun atomicInteger(value: String): String {
    if (!value.matches(Regex("[0-9]{1,100}"))) throw ProviderFailure(Failure.INVALID_RESPONSE)
    return value.trimStart('0').ifEmpty { "0" }
}

internal fun JsonObject.historyAtomic(key: String) = atomicInteger(text(key))

internal fun pageOffset(cursor: String?): Int {
    requireInput(cursor == null || cursor.matches(Regex("[0-9]{1,8}")), InputError.INVALID_QUOTE)
    return cursor?.toInt() ?: 0
}

internal fun opaqueCursor(cursor: String?): JsonObject? {
    requireInput(cursor == null || cursor.length <= 16384, InputError.INVALID_QUOTE)
    return cursor?.let {
        Json.parseToJsonElement(it) as? JsonObject ?: throw InputException(InputError.INVALID_QUOTE)
    }
}

internal suspend fun <T, R> historyParallel(items: List<T>, action: suspend (T) -> R): List<R> =
    coroutineScope {
        val semaphore = Semaphore(3)
        items.map { async { semaphore.withPermit { action(it) } } }.awaitAll()
    }

internal fun netTransfer(
    asset: Asset,
    id: String,
    before: String,
    after: String,
    peer: String = asset.address,
    status: TransferStatus = TransferStatus.CONFIRMED,
): Transfer? {
    val change = LedgerAmount.difference(before, after) ?: return null
    return Transfer(id, asset.id, change.first, peer, change.second, status)
}

internal fun sumAtomic(rows: List<JsonObject>, quantity: (JsonObject) -> String): String =
    rows.fold("0") { total, row -> Amount.add(total, quantity(row)) }

internal fun canonicalType(type: String) =
    type.replace(Regex("0x[0-9a-fA-F]+")) {
        "0x" + it.value.drop(2).trimStart('0').ifEmpty { "0" }.lowercase()
    }
