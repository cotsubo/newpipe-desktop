@file:JvmName("SmartShuffleHistory")

package org.schabi.newpipe.shuffle

import android.content.Context
import androidx.room3.useReaderConnection
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.NewPipeDatabase

/**
 * When each of these streams was last played, from NewPipe's own history (the stream_history
 * table; a stream marked as watched but never played doesn't count): epoch milliseconds by
 * "serviceId url", missing if never. Waits on the calling thread, also the main thread (the
 * player's shuffle button): the reading itself runs on Room's own threads and is a few index
 * lookups. Gives up after [timeoutMillis] (nothing known then).
 */
fun lastPlayed(
    context: Context,
    urlsByService: Map<Int, Collection<String>>,
    timeoutMillis: Long
): Map<String, Long> {
    if (urlsByService.isEmpty()) {
        return emptyMap()
    }
    val database = NewPipeDatabase.getInstance(context)
    return runBlocking {
        withTimeoutOrNull(timeoutMillis) {
            database.useReaderConnection { transactor ->
                val out = HashMap<String, Long>()
                for ((service, urls) in urlsByService) {
                    for (chunk in urls.distinct().chunked(400)) {
                        val sql = "SELECT s.url, MAX(h.access_date) FROM streams s " +
                            "JOIN stream_history h ON h.stream_id = s.uid " +
                            "WHERE s.service_id = ? AND h.repeat_count > 0 AND s.url IN (" +
                            chunk.joinToString(",") { "?" } + ") GROUP BY s.uid"
                        transactor.usePrepared(sql) { statement ->
                            statement.bindLong(1, service.toLong())
                            chunk.forEachIndexed { i, url -> statement.bindText(i + 2, url) }
                            while (statement.step()) {
                                out["$service ${statement.getText(0)}"] = statement.getLong(1)
                            }
                        }
                    }
                }
                out
            }
        }
    } ?: emptyMap()
}
