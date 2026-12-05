package es.c0n1j.blocfone.data

import es.c0n1j.blocfone.domain.BlockedCallEntry
import es.c0n1j.blocfone.domain.BlockedCallHistoryPolicy
import es.c0n1j.blocfone.domain.BlockingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedCallHistoryTest {
    private val now = 10_000_000_000L

    private fun entry(
        time: Long,
        number: String? = "+34600000000",
        mode: BlockingMode = BlockingMode.ALL_INCOMING,
        id: String = "id-$time",
        isRead: Boolean = false,
    ) = BlockedCallEntry(id, number, time, mode, isRead)

    @Test
    fun `codec round trips entries including hidden numbers and read state`() {
        val entries = listOf(
            entry(now, isRead = true),
            entry(now - 1, number = null, mode = BlockingMode.SELECTED_NUMBERS),
        )

        assertEquals(entries, BlockedCallHistoryCodec.decode(BlockedCallHistoryCodec.encode(entries)))
    }

    @Test
    fun `codec reads records written before ids and read state existed`() {
        val text = "{\"version\":1,\"entries\":[{\"number\":\"+34611\",\"time\":5,\"mode\":\"ALL_INCOMING\"}]}"

        assertEquals(
            listOf(entry(5, "+34611", id = "legacy-5-0", isRead = false)),
            BlockedCallHistoryCodec.decode(text),
        )
    }

    @Test
    fun `codec returns empty list for corrupt or foreign documents`() {
        assertTrue(BlockedCallHistoryCodec.decode("").isEmpty())
        assertTrue(BlockedCallHistoryCodec.decode("{\"version\":1,\"entr").isEmpty())
        assertTrue(BlockedCallHistoryCodec.decode("[1,2,3]").isEmpty())
        assertTrue(BlockedCallHistoryCodec.decode("{\"version\":99,\"entries\":[]}").isEmpty())
    }

    @Test
    fun `codec skips only invalid records`() {
        val text = "{\"version\":1,\"entries\":[" +
            "{\"id\":\"a\",\"number\":\"+34611\",\"time\":5,\"mode\":\"ALL_INCOMING\"}," +
            "{\"id\":\"b\",\"number\":\"+34622\",\"time\":6,\"mode\":\"NOPE\"}," +
            "{\"id\":\"c\",\"number\":\"+34633\",\"mode\":\"ALL_INCOMING\"}," +
            "\"garbage\"]}"

        assertEquals(listOf(entry(5, "+34611", id = "a")), BlockedCallHistoryCodec.decode(text))
    }

    @Test
    fun `prune drops entries older than seven days`() {
        val fresh = entry(now - BlockedCallHistoryPolicy.RETENTION_MILLIS)
        val expired = entry(now - BlockedCallHistoryPolicy.RETENTION_MILLIS - 1)

        assertEquals(listOf(fresh), BlockedCallHistoryPolicy.prune(listOf(expired, fresh), now))
    }

    @Test
    fun `prune keeps the newest hundred ordered newest first`() {
        val entries = (1L..150L).map { entry(now - it) }

        val pruned = BlockedCallHistoryPolicy.prune(entries.shuffled(), now)

        assertEquals(100, pruned.size)
        assertEquals(entries.take(100), pruned)
    }

    @Test
    fun `mark read and remove only touch the targeted entry`() {
        val first = entry(now, id = "a")
        val second = entry(now - 1, id = "b")

        assertEquals(
            listOf(first.copy(isRead = true), second),
            BlockedCallHistoryPolicy.markRead(listOf(first, second), "a"),
        )
        assertEquals(listOf(second), BlockedCallHistoryPolicy.remove(listOf(first, second), "a"))
        assertEquals(1, BlockedCallHistoryPolicy.unreadCount(listOf(first.copy(isRead = true), second)))
    }
}
