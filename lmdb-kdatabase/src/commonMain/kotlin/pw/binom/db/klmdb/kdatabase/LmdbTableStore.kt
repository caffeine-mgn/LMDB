package pw.binom.db.klmdb.kdatabase

import pw.binom.db.klmdb.LmdbDatabase
import pw.binom.db.klmdb.LmdbEnv
import pw.binom.db.klmdb.LmdbTxn

/**
 * Хранилище строк таблицы поверх LMDB — без SQL.
 *
 * ## Зачем отдельный тип, если есть `Connection`
 *
 * `Connection` из `kdatabase` — это контракт **SQL**-драйвера: `prepare(sql)`,
 * `ResultSet.columns`, `ColumnType`. LMDB не понимает SQL, и притворяться,
 * что понимает, значит обмануть потребителя.
 *
 * Но ORM (`korm`) действительно нужно хранилище строк. Поэтому разделяем:
 *
 * * [LmdbTableStore] — честный API «положи строку по ключу, найди строку по
 *   ключу, найди по индексу». ORM-адаптер (`lmdb-korm`) работает через него
 *   и **не** притворяется SQL.
 * * `Connection`-обёртка — для тех, кто хочет единый интерфейс; она умеет
 *   только подмножество и громко падает на остальном (см. `LmdbConnection`).
 *
 * Такое разделение дешевле, чем мини-SQL: не нужно писать парсер, а
 * потребитель сразу видит, что это KV, а не реляционная БД с другим лицом.
 *
 * ## Транзакции
 *
 * Все методы принимают [LmdbTxn]: у LMDB транзакция — явный объект, и
 * скрывать её значило бы делать каждую запись отдельным коммитом (медленно)
 * или держать глобальную (неверно).
 */
class LmdbTableStore(
    private val env: LmdbEnv,
    private val tables: DbRegistry,
    /** Имя таблицы. */
    val table: String,
) {
    /** База для ЗАПИСИ: создаётся при необходимости. */
    private fun dbForWrite(txn: LmdbTxn): LmdbDatabase = tables.table(table, txn)

    /**
     * База для ЧТЕНИЯ: `null`, если таблица ещё не создана.
     *
     * Создавать `dbi` внутри читающей транзакции нельзя — коммит создания
     * нового `dbi` ломает снимок читателя (см. `DbRegistry.resolveOrNull`).
     * Отсутствие таблицы означает отсутствие строк, и это честный ответ.
     */
    private fun dbForRead(txn: LmdbTxn): LmdbDatabase? = tables.tableOrNull(table, txn)

    /**
     * Записать строку по первичному ключу.
     *
     * Значение — уже сериализованные байты: формат выбирает вызывающий
     * (в ORM-адаптере это компактный бинарный формат, см. `RowCodec`).
     */
    fun put(txn: LmdbTxn, primaryKey: ByteArray, row: ByteArray, noOverwrite: Boolean = false): Boolean =
        txn.put(dbForWrite(txn), primaryKey, row, noOverwrite = noOverwrite)

    /** Найти строку по первичному ключу. `null` — нет. */
    fun get(txn: LmdbTxn, primaryKey: ByteArray): ByteArray? {
        val db = dbForRead(txn) ?: return null
        return txn.get(db, primaryKey)
    }

    /** Удалить строку. */
    fun delete(txn: LmdbTxn, primaryKey: ByteArray): Boolean {
        val db = dbForRead(txn) ?: return false
        return txn.delete(db, primaryKey)
    }

    /**
     * Все строки в порядке первичного ключа.
     *
     * Материализует список: LMDB держит снимок на время транзакции, но
     * обходить курсором дольше, чем удерживать снимок, нельзя — освобождённые
     * страницы не переиспользуются, файл пухнет.
     */
    fun all(txn: LmdbTxn): List<Pair<ByteArray, ByteArray>> {
        val db = dbForRead(txn) ?: return emptyList()
        return txn.cursor(db).use { cur -> cur.entries().map { it.key to it.value }.toList() }
    }

    /** Сколько строк в таблице. */
    fun count(): Long = tables.tableOrNull(table)?.stat()?.entries ?: 0L

    /**
     * Перебрать строки диапазоном ключей, не материализуя всё.
     *
     * `from`/`to` — границы первичного ключа, обе включительно. `null` с
     * любой стороны — открытая граница. Блок получает пары в порядке
     * возрастания ключа; обход ленивый, но **внутри транзакции** — выходить
     * из неё с открытым курсором нельзя.
     */
    fun scan(
        txn: LmdbTxn,
        from: ByteArray? = null,
        to: ByteArray? = null,
        block: (ByteArray, ByteArray) -> Unit,
    ) {
        val db = dbForRead(txn) ?: return
        txn.cursor(db).use { cur ->
            var entry = if (from != null) {
                cur.seekRange(from)
            } else {
                cur.first()
            }
            while (entry != null) {
                if (to != null && compareBytes(entry.key, to) > 0) break
                block(entry.key, entry.value)
                entry = cur.next()
            }
        }
    }

    // ---------------------------------------------------------------- индексы

    /**
     * Проиндексировать значение колонки для строки.
     *
     * Индексный ключ — `len(value)||value||pk` (см. [Schema.indexKey]), поэтому
     * один и тот же pk не может занять две позиции с одинаковым значением.
     */
    fun indexPut(
        txn: LmdbTxn,
        index: String,
        value: ByteArray,
        primaryKey: ByteArray,
    ) {
        val idb = tables.index(table, index, txn)
        txn.put(idb, Schema.indexKey(value, primaryKey), ByteArray(0))
    }

    /** Снять значение колонки с индекса. */
    fun indexDelete(
        txn: LmdbTxn,
        index: String,
        value: ByteArray,
        primaryKey: ByteArray,
    ) {
        val idb = tables.indexOrNull(table, index, txn) ?: return
        txn.delete(idb, Schema.indexKey(value, primaryKey))
    }

    /**
     * Найти первичные ключи по значению колонки.
     *
     * Диапазон по префиксу `len(value)||value` — это и есть весь смысл
     * составного индексного ключа: все строки с этим значением лежат подряд.
     */
    fun indexLookup(txn: LmdbTxn, index: String, value: ByteArray): List<ByteArray> {
        val idb = tables.indexOrNull(table, index, txn) ?: return emptyList()
        val prefix = Schema.indexPrefix(value)
        val result = mutableListOf<ByteArray>()
        txn.cursor(idb).use { cur ->
            var entry = cur.seekRange(prefix)
            while (entry != null) {
                if (!entry.key.startsWith(prefix)) break
                val pk = Schema.primaryKeyFromIndexKey(entry.key)
                if (pk.isNotEmpty()) result += pk
                entry = cur.next()
            }
        }
        return result
    }

    /** Все строки с заданным значением колонки. */
    fun findByIndex(txn: LmdbTxn, index: String, value: ByteArray): List<ByteArray> =
        indexLookup(txn, index, value).mapNotNull { pk -> get(txn, pk) }
}

/**
 * Лексикографическое сравнение байтов без знака.
 *
 * `Byte.compareTo` сравнивает **знаковые** значения, и `0x80` окажется меньше
 * `0x01`. Для ключей LMDB (где порядок — беззнаковый по байтам) это дало бы
 * неверный порядок и неправильные границы диапазона.
 */
internal fun compareBytes(a: ByteArray, b: ByteArray): Int {
    val n = minOf(a.size, b.size)
    for (i in 0 until n) {
        val x = a[i].toInt() and 0xFF
        val y = b[i].toInt() and 0xFF
        if (x != y) return x - y
    }
    return a.size - b.size
}

internal fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    for (i in prefix.indices) {
        if (this[i] != prefix[i]) return false
    }
    return true
}
