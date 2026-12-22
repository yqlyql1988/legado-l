package io.legado.tracker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

/** UI reads, timer writes and export snapshots are serialized on one worker. */
internal val worker = Executors.newSingleThreadExecutor()
internal val Context.store: Store
    get() = Store.get(applicationContext)

internal class Store private constructor(context: Context) :
    SQLiteOpenHelper(context, "reading.db", null, 1) {
    companion object {
        private var instance: Store? = null
        @Synchronized fun get(context: Context): Store =
            instance ?: Store(context).also { instance = it }
    }

    val device: String by lazy {
        val prefs = context.getSharedPreferences("tracker", Context.MODE_PRIVATE)
        prefs.getString("source", null) ?: "fanqie-${UUID.randomUUID()}".also {
            check(prefs.edit().putString("source", it).commit())
        }
    }

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE books(
            id INTEGER PRIMARY KEY, title TEXT NOT NULL, author TEXT NOT NULL, chapter TEXT NOT NULL,
            history INTEGER NOT NULL DEFAULT 0, lastRead INTEGER NOT NULL DEFAULT 0,
            exported INTEGER NOT NULL DEFAULT 0, UNIQUE(title,author))""")
        db.execSQL("""CREATE TABLE hours(
            book INTEGER REFERENCES books(id) ON DELETE CASCADE,
            day TEXT NOT NULL, hour INTEGER NOT NULL, duration INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(book,day,hour))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("未知数据版本")

    private fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun all(): List<Record> {
        val hours = mutableMapOf<Long, MutableMap<Hour, Long>>()
        readableDatabase.rawQuery("SELECT book,day,hour,duration FROM hours", null).use { c ->
            while (c.moveToNext()) hours.getOrPut(c.getLong(0)) { mutableMapOf() }[
                Hour(c.getString(1), c.getInt(2))
            ] = c.getLong(3)
        }
        return readableDatabase.rawQuery(
            "SELECT id,title,author,chapter,history,lastRead,exported FROM books ORDER BY lastRead DESC,id DESC", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(Record(
                    c.getLong(0), Book(c.getString(1), c.getString(2), c.getString(3)),
                    c.getLong(4), c.getLong(5), hours[c.getLong(0)].orEmpty(), c.getInt(6) != 0
                ))
            }
        }
    }

    private fun SQLiteDatabase.ensure(book: Book): Long {
        val matches = rawQuery("SELECT id,author,exported FROM books WHERE title=?", arrayOf(book.title)).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getString(1), c.getInt(2))) }
        }
        matches.firstOrNull { it.second == book.author }?.let { return it.first }
        matches.singleOrNull()?.let { (id, author, exported) ->
            if (book.author.isEmpty()) return id
            if (author.isEmpty()) {
                if (exported == 0) execSQL("UPDATE books SET author=? WHERE id=?", arrayOf<Any>(book.author, id))
                return id
            }
        }
        return compileStatement("INSERT INTO books(title,author,chapter) VALUES(?,?,?)").use {
            it.bindString(1, book.title)
            it.bindString(2, book.author)
            it.bindString(3, book.chapter)
            it.executeInsert()
        }
    }

    fun capture(books: Collection<Book>) = transaction {
        books.forEach { ensure(it) }
    }

    fun add(book: Book, end: Long, duration: Long, zone: ZoneId) = transaction {
        val id = ensure(book)
        execSQL("""UPDATE books SET lastRead=?,chapter=coalesce(nullif(?,''),chapter) WHERE id=?""",
            arrayOf<Any>(end, book.chapter, id))
        for ((key, amount) in splitHours(end - duration, end, zone)) {
            val args = arrayOf<Any>(id, key.date, key.hour)
            execSQL("INSERT OR IGNORE INTO hours(book,day,hour) VALUES(?,?,?)", args)
            execSQL("UPDATE hours SET duration=duration+? WHERE book=? AND day=? AND hour=?",
                arrayOf<Any>(amount, *args))
        }
    }

    fun save(previous: Record?, book: Book, history: Long, lastRead: Long) = transaction {
        if (previous == null) {
            execSQL("INSERT INTO books(title,author,chapter,history,lastRead) VALUES(?,?,?,?,?)",
                arrayOf<Any>(book.title, book.author, book.chapter, history, lastRead))
        } else {
            require(!previous.exported || previous.book.copy(chapter = book.chapter) == book)
            execSQL("UPDATE books SET title=?,author=?,chapter=?,history=?,lastRead=max(lastRead,?) WHERE id=?",
                arrayOf<Any>(book.title, book.author, book.chapter, history, lastRead, previous.id))
        }
    }

    fun exported(records: List<Record>) = transaction {
        records.filter { it.total > 0 && !it.exported }.forEach {
            execSQL("UPDATE books SET exported=1 WHERE id=?", arrayOf(it.id))
        }
    }

    fun remove(record: Record) {
        writableDatabase.delete("books", "id=?", arrayOf(record.id.toString()))
    }
}
