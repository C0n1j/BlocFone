package es.c0n1j.blocfone.data

import android.content.Context
import android.util.AtomicFile
import es.c0n1j.blocfone.domain.BlockedCallEntry
import es.c0n1j.blocfone.domain.BlockedCallHistoryPolicy
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single process-wide owner of the blocked-call history file. Writes run in an
 * application-lifetime scope so they survive the call-screening service being
 * destroyed, and are serialized by [mutex].
 */
class BlockedCallHistoryRepository private constructor(context: Context) {
    // noBackupFilesDir is excluded from cloud backup and device-to-device transfer.
    private val file = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var cache: List<BlockedCallEntry>? = null
    private val _entries = MutableStateFlow<List<BlockedCallEntry>>(emptyList())

    val entries: StateFlow<List<BlockedCallEntry>> = _entries

    fun record(entry: BlockedCallEntry) = mutate { it + entry }

    fun markRead(id: String) = mutate { BlockedCallHistoryPolicy.markRead(it, id) }

    fun delete(id: String) = mutate { BlockedCallHistoryPolicy.remove(it, id) }

    /** Loads from disk and drops expired entries. Call on every resume. */
    fun prune() = mutate { it }

    fun clear() = mutate { emptyList() }

    private fun mutate(transform: (List<BlockedCallEntry>) -> List<BlockedCallEntry>) {
        scope.launch {
            mutex.withLock {
                runCatching {
                    val current = cache ?: readFromDisk()
                    val next = BlockedCallHistoryPolicy.prune(transform(current), System.currentTimeMillis())
                    cache = next
                    _entries.value = next
                    if (next != current || !file.baseFile.exists()) writeToDisk(next)
                }
            }
        }
    }

    private fun readFromDisk(): List<BlockedCallEntry> {
        if (!file.baseFile.exists()) return emptyList()
        val text = runCatching { file.readFully().toString(Charsets.UTF_8) }.getOrDefault("")
        return BlockedCallHistoryCodec.decode(text)
    }

    private fun writeToDisk(entries: List<BlockedCallEntry>) {
        val stream = file.startWrite()
        try {
            stream.write(BlockedCallHistoryCodec.encode(entries).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }

    companion object {
        private const val FILE_NAME = "blocked_calls_history.json"

        @Volatile
        private var instance: BlockedCallHistoryRepository? = null

        fun getInstance(context: Context): BlockedCallHistoryRepository =
            instance ?: synchronized(this) {
                instance ?: BlockedCallHistoryRepository(context.applicationContext).also { instance = it }
            }
    }
}
