package es.c0n1j.blocfone.domain

data class BlockedCallEntry(
    val id: String,
    /** Canonical number, or null when the caller was hidden. */
    val number: String?,
    val timestampMillis: Long,
    val mode: BlockingMode,
    val isRead: Boolean = false,
)

object BlockedCallHistoryPolicy {
    const val RETENTION_MILLIS: Long = 7L * 24 * 60 * 60 * 1000
    const val MAX_ENTRIES: Int = 100

    /** Drops expired entries, orders newest first and keeps at most [MAX_ENTRIES]. */
    fun prune(entries: List<BlockedCallEntry>, nowMillis: Long): List<BlockedCallEntry> {
        val oldestAllowed = nowMillis - RETENTION_MILLIS
        return entries
            .filter { it.timestampMillis >= oldestAllowed }
            .sortedByDescending { it.timestampMillis }
            .take(MAX_ENTRIES)
    }

    fun markRead(entries: List<BlockedCallEntry>, id: String): List<BlockedCallEntry> =
        entries.map { if (it.id == id) it.copy(isRead = true) else it }

    fun remove(entries: List<BlockedCallEntry>, id: String): List<BlockedCallEntry> =
        entries.filterNot { it.id == id }

    fun unreadCount(entries: List<BlockedCallEntry>): Int = entries.count { !it.isRead }
}
