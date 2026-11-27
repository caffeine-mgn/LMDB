package pw.binom.db.klmdb.kdatabase

import pw.binom.db.klmdb.LmdbDatabase
import pw.binom.db.klmdb.LmdbEnv
import pw.binom.db.klmdb.LmdbTxn

/**
 * Схема хранения таблиц и индексов поверх LMDB.
 *
 * ## Как реляционная модель ложится на ключ-значение
 *
 * LMDB — это сортированное хранилище байтовых ключей. Таблица в нём — это
 * отдельная база (DBI), где ключ — первичный ключ, а значение — сериализованная
 * строка. Индекс — ещё одна база, где ключ — `значение колонки + первичный
 * ключ`, а значение пустое (или ссылка для не-уникальных индексов).
 *
 * ## Почему ключ индекса составной
 *
 * Без первичного ключа в конце индекса два ряда с одинаковым значением
 * колонки дали бы один ключ. В LMDB это либо перезапись (без `DUPSORT`) — и
 * тогда одна строка исчезает из индекса, либо дубли (`DUPSORT`) — но тогда
 * индекс обязан быть отсортирован по значению, а выборка «все строки с
 * колонкой = X» требует `count` и обхода дублей. Составной ключ проще:
 * `X||pk` уникален всегда, а диапазон по префиксу `X||` даёт все строки.
 *
 * ## Почему разделитель — длина, а не символ
 *
 * `значение + 0x00 + pk` ломается, если значение содержит `0x00` (а байты
 * могут). Поэтому индексный ключ кодируется как `uint32be(len(value)) ||
 * value || pk`. BE-порядок сохраняет лексикографическую сортировку по длине,
 * а внутри одинаковой длины — по значению.
 */
object Schema {

    /** Префикс служебных баз, чтобы не столкнуться с пользовательскими именами. */
    private const val INTERNAL_PREFIX = "__klmdb_"

    /** Имя базы данных таблицы. */
    fun tableDbName(table: String): String = "t_$table"

    /** Имя базы индекса. */
    fun indexDbName(table: String, index: String): String = "i_${table}_$index"

    /**
     * Имя служебной базы с метаданными схемы.
     *
     * Хранит, какие таблицы и индексы уже созданы: `createSchema` идемпотентен,
     * а без метаданных пришлось бы каждый раз обходить все DBI окружения.
     */
    fun metaDbName(): String = "${INTERNAL_PREFIX}meta"

    /**
     * Составной ключ индекса: `uint32be(len(value)) || value || pk`.
     *
     * Длина в начале, а не в конце: при сортировке ключей LMDB сравнивает
     * байты слева направо, и префикс длины даёт группировку по значению
     * независимо от содержимого (в том числе с `0x00` внутри).
     */
    fun indexKey(value: ByteArray, primaryKey: ByteArray): ByteArray {
        val out = ByteArray(4 + value.size + primaryKey.size)
        val len = value.size
        out[0] = (len ushr 24).toByte()
        out[1] = (len ushr 16).toByte()
        out[2] = (len ushr 8).toByte()
        out[3] = len.toByte()
        value.copyInto(out, 4)
        primaryKey.copyInto(out, 4 + value.size)
        return out
    }

    /** Префикс для диапазонного поиска по значению индекса. */
    fun indexPrefix(value: ByteArray): ByteArray {
        val out = ByteArray(4 + value.size)
        val len = value.size
        out[0] = (len ushr 24).toByte()
        out[1] = (len ushr 16).toByte()
        out[2] = (len ushr 8).toByte()
        out[3] = len.toByte()
        value.copyInto(out, 4)
        return out
    }

    /** Первичный ключ из индексного ключа (отрезает префикс длины и значение). */
    fun primaryKeyFromIndexKey(indexKey: ByteArray): ByteArray {
        if (indexKey.size < 4) return ByteArray(0)
        val valueLen = ((indexKey[0].toInt() and 0xFF) shl 24) or
            ((indexKey[1].toInt() and 0xFF) shl 16) or
            ((indexKey[2].toInt() and 0xFF) shl 8) or
            (indexKey[3].toInt() and 0xFF)
        val start = 4 + valueLen
        if (start > indexKey.size) return ByteArray(0)
        return indexKey.copyOfRange(start, indexKey.size)
    }
}

/**
 * Открытые базы одного окружения, с кэшем по имени.
 *
 * ## Зачем кэш нужен здесь, если он есть в `LmdbEnv.database`
 *
 * `LmdbEnv.database` кэширует по имени, но адаптер строит имена из схемы
 * (`t_users`, `i_users_email`) и обращается к ним на каждый запрос. Кэш на
 * уровне адаптера убирает ещё и построение строки имени.
 */
class DbRegistry(private val env: LmdbEnv) {

    /**
     * Открыть (или взять из кэша) базу так, чтобы это работало и внутри
     * пользовательской транзакции.
     *
     * ## Почему нельзя просто позвать `env.database()`
     *
     * `env.database()` берёт **свою** пишущую транзакцию и коммитит её. Если
     * адаптер вызывает его изнутри `env.write { txn -> ... }`, LMDB получает
     * вторую пишущую транзакцию на то же окружение и встаёт навсегда: писатель
     * один, и он ждёт сам себя. Проверено — тест висел на первом `put`.
     *
     * Поэтому: если база уже открыта — берём из кэша; если у нас на руках
     * транзакция — открываем в ней; и только если ни того, ни другого нет,
     * идём в `env.database()`.
     */
    /**
     * Найти базу или `null`, если её ещё нет.
     *
     * ## ГЛАВНОЕ ПРАВИЛО LMDB, найденное на живом C
     *
     * Коммит пишущей транзакции, создающей НОВЫЙ `dbi`, ломает уже открытую
     * читающую транзакцию: последующий `mdb_get` в ней возвращает `EINVAL` (22).
     * Воспроизведено на чистом C, без единой строки Kotlin:
     *
     * ```
     * mdb_txn_begin(env, NULL, MDB_RDONLY, &rd);   // читатель открыт
     * mdb_txn_begin(env, NULL, 0, &wr);            // писатель рядом
     * mdb_dbi_open(wr, "t", MDB_CREATE, &dbi);     // создан новый dbi
     * mdb_txn_commit(wr);                          // ← снимок читателя испорчен
     * mdb_get(rd, dbi, &k, &v);                     // = 22 (EINVAL)
     * ```
     *
     * Поэтому создание `dbi` **никогда** не происходит внутри читающей
     * транзакции. Если база не открыта и мы в читающей — возвращаем `null`
     * («данных нет»), а не создаём её.
     *
     * Отдельно проверено, что `mdb_dbi_open` **существующей** базы без
     * `MDB_CREATE` в read-only транзакции разрешён и снимок не портит.
     *
     * @return база или `null`, если её нет и создать сейчас нельзя.
     */
    fun resolveOrNull(name: String, txn: LmdbTxn?): LmdbDatabase? {
        env.databaseOrNull(name)?.let { return it }

        if (txn == null) {
            // Ни транзакции, ни кэша: можно взять собственную пишущую.
            return env.database(name, create = true)
        }
        if (!txn.isReadOnly) {
            // Пишущая транзакция вызывающего: создаём в ней, коммит — его дело.
            val db = txn.openDatabase(name, create = true)
            env.rememberDatabase(name, db)
            return db
        }
        // Читающая: только открыть существующую, без CREATE.
        val existing = txn.tryOpenDatabase(name) ?: return null
        env.rememberDatabase(name, existing)
        return existing
    }

    /** Как [resolveOrNull], но отсутствие базы — ошибка (для записи). */
    fun resolve(name: String, txn: LmdbTxn?): LmdbDatabase = resolveOrNull(name, txn)
        ?: throw IllegalStateException(
            "база «$name» ещё не создана, а создать её внутри читающей транзакции " +
                "нельзя: коммит создания нового dbi ломает снимок читателя. " +
                "Создайте базу в пишущей транзакции (env.write { ... }).",
        )

    fun table(table: String, txn: LmdbTxn? = null): LmdbDatabase =
        resolve(Schema.tableDbName(table), txn)

    /** Таблица или `null`, если ещё не создана (безопасно в читающей транзакции). */
    fun tableOrNull(table: String, txn: LmdbTxn? = null): LmdbDatabase? =
        resolveOrNull(Schema.tableDbName(table), txn)

    fun index(table: String, index: String, txn: LmdbTxn? = null): LmdbDatabase =
        resolve(Schema.indexDbName(table, index), txn)

    /** Индекс или `null`, если ещё не создан. */
    fun indexOrNull(table: String, index: String, txn: LmdbTxn? = null): LmdbDatabase? =
        resolveOrNull(Schema.indexDbName(table, index), txn)

    fun meta(txn: LmdbTxn? = null): LmdbDatabase = resolve(Schema.metaDbName(), txn)
}
