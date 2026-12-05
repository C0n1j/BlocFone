package es.c0n1j.blocfone.data

import es.c0n1j.blocfone.domain.BlockedCallEntry
import es.c0n1j.blocfone.domain.BlockingMode
import org.json.JSONArray
import org.json.JSONObject

object BlockedCallHistoryCodec {
    private const val VERSION = 1
    private const val KEY_VERSION = "version"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_ID = "id"
    private const val KEY_NUMBER = "number"
    private const val KEY_TIME = "time"
    private const val KEY_MODE = "mode"
    private const val KEY_READ = "read"

    fun encode(entries: List<BlockedCallEntry>): String {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject().apply {
                    put(KEY_ID, entry.id)
                    entry.number?.let { put(KEY_NUMBER, it) }
                    put(KEY_TIME, entry.timestampMillis)
                    put(KEY_MODE, entry.mode.name)
                    put(KEY_READ, entry.isRead)
                },
            )
        }
        return JSONObject().put(KEY_VERSION, VERSION).put(KEY_ENTRIES, array).toString()
    }

    /**
     * Never throws. An unreadable document yields an empty list and an invalid
     * record is skipped without discarding the valid ones.
     */
    fun decode(text: String): List<BlockedCallEntry> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        if (root.optInt(KEY_VERSION, -1) != VERSION) return emptyList()
        val array = root.optJSONArray(KEY_ENTRIES) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                val time = item.getLong(KEY_TIME)
                BlockedCallEntry(
                    // Records written before ids existed get a stable derived id.
                    id = if (item.has(KEY_ID)) item.getString(KEY_ID) else "legacy-$time-$index",
                    number = if (item.has(KEY_NUMBER)) item.getString(KEY_NUMBER) else null,
                    timestampMillis = time,
                    mode = BlockingMode.valueOf(item.getString(KEY_MODE)),
                    isRead = item.optBoolean(KEY_READ, false),
                )
            }.getOrNull()
        }
    }
}
