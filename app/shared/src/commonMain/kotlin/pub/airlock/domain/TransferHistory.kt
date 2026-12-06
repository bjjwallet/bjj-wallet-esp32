package pub.airlock.domain

object TransferHistory {
    private val hexHash = Regex("(?:0x)?[a-fA-F0-9]{64}")

    private fun normalizeHex(value: String) = value.removePrefix("0x").lowercase()

    private fun root(tx: Transfer): Pair<String, String> =
        tx.assetId to
            (tx.id.split(':').firstOrNull { hexHash.matches(it) }?.let(::normalizeHex) ?: tx.id)

    private fun exact(tx: Transfer): Pair<String, String> {
        val prefix = tx.id.substringBefore(':')
        val id =
            if (hexHash.matches(prefix)) normalizeHex(prefix) + tx.id.removePrefix(prefix)
            else tx.id
        return tx.assetId to id
    }

    private fun isRoot(tx: Transfer): Boolean =
        (if (hexHash.matches(tx.id)) normalizeHex(tx.id) else tx.id) == root(tx).second

    /**
     * Durable union: a partial provider page must never delete another event or reviewed payment.
     */
    fun cache(local: List<Transfer>, remote: List<Transfer>): List<Transfer> {
        val previous = local.associateBy(::exact)
        val updated = remote.associateBy(::exact)
        return local.filterNot { exact(it) in updated }.distinctBy(::exact) +
            updated.values.map { incoming ->
                previous[exact(incoming)]?.takeIf { !it.incoming }?.copy(status = incoming.status)
                    ?: incoming
            }
    }

    /** Display reconciliation hides a reviewed aggregate only when itemized events supersede it. */
    fun merge(local: List<Transfer>, remote: List<Transfer>): List<Transfer> {
        val combined = cache(local, remote)
        val grouped = combined.groupBy(::root)
        return grouped.values.flatMap { cached ->
            val hasCanonicalEvents =
                cached.any { it.id.matches(Regex("0x[0-9a-fA-F]{64}:(?:[0-9]+|internal:[0-9_]+)")) }
            val group =
                if (hasCanonicalEvents) cached.filterNot { it.id.contains(":${it.assetId}:") }
                else cached
            val reviewed = group.firstOrNull { !it.incoming && isRoot(it) }
            val outgoingEvents = group.filter { !it.incoming && !isRoot(it) }
            val incomingEvents = group.filter { it.incoming && !isRoot(it) }
            val normalized =
                group.filterNot { tx ->
                    (tx.incoming && isRoot(tx) && incomingEvents.isNotEmpty()) ||
                        (tx == reviewed && outgoingEvents.size > 1) ||
                        (reviewed != null &&
                            outgoingEvents.size == 1 &&
                            tx == outgoingEvents.single())
                }
            normalized.map { tx ->
                if (tx == reviewed && outgoingEvents.size == 1)
                    tx.copy(status = outgoingEvents.single().status)
                else tx
            }
        }
    }
}
