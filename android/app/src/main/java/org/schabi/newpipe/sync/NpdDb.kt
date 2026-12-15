@file:JvmName("NpdDb")

package org.schabi.newpipe.sync

import android.annotation.SuppressLint
import android.content.Context
import androidx.room3.util.performBlocking
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import npd.sync.PhoneClient
import npd.sync.Sql
import org.schabi.newpipe.NewPipeDatabase

/**
 * Runs the shared sync code on NewPipe's database, on the calling (background) thread. A write
 * is one transaction; afterwards Room tells NewPipe's screens that the tables changed.
 */
@SuppressLint("RestrictedApi")
@Throws(Exception::class)
fun <T> perform(context: Context, write: Boolean, work: PhoneClient.Work<T>): T =
    performBlocking(NewPipeDatabase.getInstance(context), !write, write) { connection ->
        work.run(ConnectionSql(connection))
    }

private class ConnectionSql(private val connection: SQLiteConnection) : Sql {
    override fun rows(sql: String, vararg args: Any?): MutableList<Array<Any?>> {
        val statement = connection.prepare(sql)
        try {
            bind(statement, args)
            val out = ArrayList<Array<Any?>>()
            while (statement.step()) {
                val n = statement.getColumnCount()
                out.add(Array(n) { i -> value(statement, i) })
            }
            return out
        } finally {
            statement.close()
        }
    }

    override fun exec(sql: String, vararg args: Any?): Int {
        val statement = connection.prepare(sql)
        try {
            bind(statement, args)
            while (statement.step()) {
                // run to the end
            }
        } finally {
            statement.close()
        }
        return single("SELECT changes()").toInt()
    }

    override fun insert(sql: String, vararg args: Any?): Long {
        exec(sql, *args)
        return single("SELECT last_insert_rowid()")
    }

    private fun single(sql: String): Long {
        val statement = connection.prepare(sql)
        try {
            return if (statement.step()) statement.getLong(0) else 0L
        } finally {
            statement.close()
        }
    }

    private fun bind(statement: SQLiteStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            val at = i + 1
            when (a) {
                null -> statement.bindNull(at)
                is Boolean -> statement.bindLong(at, if (a) 1L else 0L)
                is Double -> statement.bindDouble(at, a)
                is Float -> statement.bindDouble(at, a.toDouble())
                is Number -> statement.bindLong(at, a.toLong())
                is ByteArray -> statement.bindBlob(at, a)
                else -> statement.bindText(at, a.toString())
            }
        }
    }

    // SQLite's column types: 1 integer, 2 float, 3 text, 4 blob, 5 null
    private fun value(statement: SQLiteStatement, i: Int): Any? = when (statement.getColumnType(i)) {
        1 -> statement.getLong(i)
        2 -> statement.getDouble(i)
        4 -> statement.getBlob(i)
        5 -> null
        else -> statement.getText(i)
    }
}
