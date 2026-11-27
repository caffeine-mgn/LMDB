package pw.binom.db.klmdb

/**
 * Именованная база внутри окружения.
 *
 * ## Что это такое
 *
 * Отдельное B-дерево в том же файле. `dbi` — это номер дерева внутри
 * окружения, а не дескриптор файла: он живёт, пока живо окружение, и
 * закрывается через [LmdbEnv] (или `mdb_dbi_close`).
 *
 * ## Зачем `dbi` кэшируется
 *
 * `mdb_dbi_open` внутри LMDB кэшируется по имени, но каждый вызов — это
 * поиск в таблице под блокировкой. Держать [handle] в объекте дешевле: он
 * неизменен на всё время жизни базы.
 *
 * ⚠️ `dbi` валиден только после коммита транзакции, в которой база была
 * открыта. Если открыть базу в транзакции и не закоммитить, `dbi` умрёт
 * вместе с ней. Поэтому [LmdbEnv.openDatabase] открывает базу отдельной
 * транзакцией и сразу её коммитит.
 */
class LmdbDatabase internal constructor(
    private val env: LmdbEnv,
    private val handle: Long,
    /** Имя базы; `null` — главная (безымянная). */
    val name: String?,
) {
    /** Номер дерева внутри окружения. */
    val dbi: Int get() = handle.toInt()

    /**
     * Статистика этого дерева: размер страницы, глубина, число записей.
     *
     * Читается в собственной читающей транзакции, поэтому объект базы не
     * требует открытой транзакции у вызывающего. `entries` — единственный
     * честный ответ на вопрос «сколько записей»: размер файла его не даёт
     * (удалённые страницы остаются в файле до переиспользования).
     */
    fun stat(): LmdbStat {
        val out = LongArray(6)
        return env.read { tx ->
            val rc = LmdbNative.stat(tx.rawHandle(), handle, out)
            if (rc != LmdbResult.SUCCESS) throw env.fail(rc, "stat")
            LmdbStat(
                pageSize = out[0].toInt(),
                depth = out[1].toInt(),
                branchPages = out[2],
                leafPages = out[3],
                overflowPages = out[4],
                entries = out[5],
            )
        }
    }

    internal fun rawDbi(): Long = handle

    override fun toString(): String = "LmdbDatabase(name=$name, dbi=$dbi)"
}

/**
 * Курсор — позиция внутри B-дерева.
 *
 * ## Зачем курсор, если есть `get`
 *
 * `get` умеет ровно одно: точное попадание по ключу. Всё остальное — обход
 * по порядку, диапазоны, «первый ключ больше заданного», дубли — только
 * курсором. Ключи в LMDB всегда отсортированы (лексикографически для
 * байтов, численно для `MDB_INTEGERKEY`), поэтому диапазонный запрос — это
 * `SET_RANGE` плюс последовательные `NEXT`.
 *
 * ## Правило одной операции
 *
 * Данные, полученные [get], валидны до следующего вызова курсора: они
 * указывают внутрь отображённого файла. Kotlin-обёртка копирует их сразу,
 * поэтому снаружи об этом думать не нужно.
 */
class LmdbCursor internal constructor(
    private val txn: LmdbTxn,
    private val handle: Long,
) : AutoCloseable {

    private var closed = false

    /** Курсор пригоден к работе. */
    val isOpen: Boolean get() = !closed

    /**
     * Текущая пара.
     *
     * `null` — за пределами базы (после последней записи, до первой, пустая
     * база). Возвращать исключение на «конец данных» значило бы заставить
     * каждый цикл обхода ловить его.
     */
    fun get(op: Int, key: ByteArray? = null, value: ByteArray? = null): LmdbEntry? =
        checkOpen {
            val len = LongArray(2)
            val rc = LmdbNative.cursorGet(handle, op, key, value, len)
            when (rc) {
                LmdbResult.SUCCESS -> LmdbEntry(
                    key = LmdbNative.outBytes(LmdbSlot.KEY, len[0]),
                    value = LmdbNative.outBytes(LmdbSlot.VALUE, len[1]),
                )
                LmdbResult.NOTFOUND -> null
                else -> throw txn.env.fail(rc, "cursor_get($op)")
            }
        }

    /** Первая пара по порядку ключей. */
    fun first(): LmdbEntry? = get(LmdbConstants.MDB_FIRST)

    /** Последняя пара. */
    fun last(): LmdbEntry? = get(LmdbConstants.MDB_LAST)

    /**
     * Следующая пара.
     *
     * [noDuplicate] перешагивает через дубли: полезно, когда нужен список
     * уникальных ключей базы с `MDB_DUPSORT`.
     */
    fun next(noDuplicate: Boolean = false): LmdbEntry? =
        get(if (noDuplicate) LmdbConstants.MDB_NEXT_NODUP else LmdbConstants.MDB_NEXT)

    /** Предыдущая пара. */
    fun prev(): LmdbEntry? = get(LmdbConstants.MDB_PREV)

    /** Встать на точный ключ. `null` — ключа нет. */
    fun seek(key: ByteArray): LmdbEntry? = get(LmdbConstants.MDB_SET_KEY, key = key)

    /**
     * Встать на первый ключ, который **не меньше** [key].
     *
     * Основа диапазонных запросов: `seekRange(from)` затем [next] до тех пор,
     * пока ключ не вышел за границу.
     */
    fun seekRange(key: ByteArray): LmdbEntry? = get(LmdbConstants.MDB_SET_RANGE, key = key)

    /**
     * Обход всех пар вперёд.
     *
     * Последовательность ленивая: каждая итерация — один `mdb_cursor_get`.
     * Курсор позиционируется на первую запись, поэтому `forEach` пустой базы
     * даст ноль итераций.
     *
     * ⚠️ Модифицировать базу во время обхода нельзя: запись сдвигает страницы
     * и курсор теряет позицию. Меняете — сначала соберите список.
     */
    fun entries(from: Int = LmdbConstants.MDB_FIRST, forward: Boolean = true):
        Sequence<LmdbEntry> = sequence {
        var entry = get(from)
        while (entry != null) {
            yield(entry)
            entry = get(
                if (forward) LmdbConstants.MDB_NEXT else LmdbConstants.MDB_PREV,
            )
        }
    }

    /** Сколько значений у текущего ключа (для базы с дублями). */
    fun count(): Long = checkOpen { LmdbNative.cursorCount(handle) }

    /** Записать пару через курсор. */
    fun put(key: ByteArray, value: ByteArray, noOverwrite: Boolean = false): Boolean =
        checkOpen {
            val flags = if (noOverwrite) LmdbConstants.MDB_NOOVERWRITE else 0
            val rc = LmdbNative.cursorPut(handle, key, value, flags)
            when (rc) {
                LmdbResult.SUCCESS -> true
                LmdbResult.KEYEXIST -> false
                else -> throw txn.env.fail(rc, "cursor_put")
            }
        }

    /** Удалить пару под курсором. */
    fun delete() = checkOpen {
        val rc = LmdbNative.cursorDel(handle, 0)
        if (rc != LmdbResult.SUCCESS) throw txn.env.fail(rc, "cursor_del")
    }

    /**
     * Закрыть курсор.
     *
     * Курсоры живут внутри транзакции: закрывать их можно в любом порядке, но
     * **до** завершения транзакции. После коммита указатель на курсор
     * недействителен, и `mdb_cursor_close` по нему — падение.
     */
    override fun close() {
        if (closed) return
        closed = true
        LmdbNative.cursorClose(handle)
    }

    internal inline fun <T> checkOpen(block: () -> T): T {
        if (closed) throw IllegalStateException("курсор уже закрыт")
        return block()
    }
}
