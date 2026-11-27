package pw.binom.db.klmdb

/**
 * Транзакция LMDB.
 *
 * ## Зачем она в публичном API
 *
 * Можно было бы спрятать транзакции за `env.write { db -> ... }`, и для
 * типового случая это делается. Но LMDB — это про атомарность нескольких
 * операций над несколькими базами в одном коммите: без явного объекта
 * вызывающий не сможет ни сделать серию записей атомарной, ни удержать
 * читающий снимок на время сложного обхода.
 *
 * ## Обязательства вызывающего
 *
 * Транзакция **обязана** быть завершена ровно один раз — [commit] или
 * [abort]. Для `use { }` это делает [close], который прерывает
 * незакоммиченную транзакцию: молчаливый коммит при выходе из блока был бы
 * опаснее, чем молчаливый откат.
 *
 * ## Порядок и вложенность
 *
 * Вложенные пишущие транзакции LMDB не поддерживает (в 1.0 появились
 * читающие под пишущей). Поэтому `write { write { } }` — ошибка `MDB_BAD_TXN`,
 * а не «второй уровень». Проверка на стороне Kotlin: см. [failed].
 */
class LmdbTxn internal constructor(
    val env: LmdbEnv,
    private val handle: Long,
    /** Только для чтения. */
    val isReadOnly: Boolean,
) : AutoCloseable {

    private var finished = false

    /** Идентификатор транзакции — растёт монотонно на каждом коммите. */
    val id: Long get() = LmdbNative.txnId(handle)

    /** Открыта ли транзакция. После коммита или отката — `false`. */
    val isActive: Boolean get() = !finished

    // ---------------------------------------------------------------- базы

    /**
     * Открыть именованную базу.
     *
     * [create] создаёт её при отсутствии. Имя кэшируется внутри LMDB, поэтому
     * повторный вызов на той же транзакции дешёв; `dbi` при этом один и тот же.
     *
     * `null` — главная (безымянная) база окружения.
     */
    fun openDatabase(
        name: String?,
        create: Boolean = true,
        duplicateKeys: Boolean = false,
        integerKeys: Boolean = false,
    ): LmdbDatabase = checkActive {
        var flags = 0
        if (create) flags = flags or LmdbConstants.MDB_CREATE
        if (duplicateKeys) flags = flags or LmdbConstants.MDB_DUPSORT
        if (integerKeys) flags = flags or LmdbConstants.MDB_INTEGERKEY

        val out = LongArray(1)
        val rc = LmdbNative.dbiOpen(handle, name, flags, out)
        if (rc != LmdbResult.SUCCESS) throw env.fail(rc, "dbi_open($name)")
        LmdbDatabase(env, out[0], name)
    }

    /**
     * Открыть **существующую** базу, не создавая её.
     *
     * `null` — базы нет. Это единственный законный способ открыть базу внутри
     * читающей транзакции: `MDB_CREATE` в read-only даёт `MDB_IS_READONLY`, а
     * коммит пишущей транзакции, создающей новый `dbi`, **ломает уже открытый
     * читатель** — проверено на чистом C: `mdb_get` в старом читателе
     * возвращает `EINVAL` после такого коммита.
     */
    fun tryOpenDatabase(name: String?, duplicateKeys: Boolean = false, integerKeys: Boolean = false): LmdbDatabase? =
        checkActive {
            var flags = 0
            if (duplicateKeys) flags = flags or LmdbConstants.MDB_DUPSORT
            if (integerKeys) flags = flags or LmdbConstants.MDB_INTEGERKEY
            val out = LongArray(1)
            val rc = LmdbNative.dbiOpen(handle, name, flags, out)
            when (rc) {
                LmdbResult.SUCCESS -> LmdbDatabase(env, out[0], name)
                LmdbResult.NOTFOUND -> null
                else -> throw env.fail(rc, "dbi_open($name)")
            }
        }

    /** Удалить все записи базы. `delete = true` убирает и саму базу. */
    fun dropDatabase(db: LmdbDatabase, delete: Boolean = false) = checkActive {
        val rc = LmdbNative.drop(handle, db.rawDbi(), delete)
        if (rc != LmdbResult.SUCCESS) throw env.fail(rc, "drop")
    }

    // ---------------------------------------------------------- запись/чтение

    /**
     * Прочитать значение по ключу.
     *
     * `null` — ключа нет. Это не ошибка: в KV-хранилище «нет данных» —
     * нормальное состояние, и заставлять вызывающего ловить исключение ради
     * проверки наличия значило бы сделать `if (exists)` дороже самого чтения.
     */
    fun get(db: LmdbDatabase, key: ByteArray): ByteArray? = checkActive {
        val len = LongArray(1)
        val rc = LmdbNative.get(handle, db.rawDbi(), key, len)
        when (rc) {
            LmdbResult.SUCCESS -> LmdbNative.outBytes(LmdbSlot.VALUE, len[0])
            LmdbResult.NOTFOUND -> null
            else -> throw env.fail(rc, "get")
        }
    }

    /** Есть ли ключ. Дешевле [get] тем, что значение не копируется. */
    fun contains(db: LmdbDatabase, key: ByteArray): Boolean = checkActive {
        // Отдельной mdb_exists в 1.0 нет; позиционируем курсор и сразу закрываем.
        val rc = IntArray(1)
        val cur = LmdbNative.cursorOpen(handle, db.rawDbi(), rc)
        if (cur == 0L) throw env.fail(rc[0], "cursor_open")
        try {
            val out = LongArray(2)
            LmdbNative.cursorGet(cur, LmdbConstants.MDB_SET_KEY, key, null, out) == LmdbResult.SUCCESS
        } finally {
            LmdbNative.cursorClose(cur)
        }
    }

    /**
     * Записать пару.
     *
     * [noOverwrite] превращает перезапись в `false` вместо исключения — это
     * то, что нужно для «вставить, если нет» без гонки.
     */
    fun put(
        db: LmdbDatabase,
        key: ByteArray,
        value: ByteArray,
        noOverwrite: Boolean = false,
        append: Boolean = false,
    ): Boolean = checkActive {
        var flags = 0
        if (noOverwrite) flags = flags or LmdbConstants.MDB_NOOVERWRITE
        if (append) flags = flags or LmdbConstants.MDB_APPEND
        val rc = LmdbNative.put(handle, db.rawDbi(), key, value, flags)
        when (rc) {
            LmdbResult.SUCCESS -> true
            LmdbResult.KEYEXIST -> false
            else -> throw env.fail(rc, "put")
        }
    }

    /**
     * Удалить ключ.
     *
     * [value] = `null` — удалить ключ целиком (в базе с дублями — все значения).
     * Возвращает `false`, если ключа не было.
     */
    fun delete(db: LmdbDatabase, key: ByteArray, value: ByteArray? = null): Boolean =
        checkActive {
            val rc = LmdbNative.del(handle, db.rawDbi(), key, value)
            when (rc) {
                LmdbResult.SUCCESS -> true
                LmdbResult.NOTFOUND -> false
                else -> throw env.fail(rc, "del")
            }
        }

    /** Курсор для обхода базы. Закрывать через [LmdbCursor.use]. */
    fun cursor(db: LmdbDatabase): LmdbCursor = checkActive {
        val rc = IntArray(1)
        val cur = LmdbNative.cursorOpen(handle, db.rawDbi(), rc)
        if (cur == 0L) throw env.fail(rc[0], "cursor_open")
        LmdbCursor(this, cur)
    }

    // ------------------------------------------------------------ завершение

    /**
     * Зафиксировать изменения.
     *
     * Для читающей транзакции коммит бессмысленен, но безопасен — LMDB просто
     * отпускает снимок. Повторный вызов бросает: двойной коммит означал бы,
     * что вызывающий не понимает, в каком состоянии транзакция.
     */
    fun commit() {
        if (finished) throw IllegalStateException("транзакция уже завершена")
        finished = true
        val rc = LmdbNative.txnCommit(handle)
        if (rc != LmdbResult.SUCCESS) throw env.fail(rc, "txn_commit")
    }

    /** Отменить изменения. Повторный вызов — ошибка. */
    fun abort() {
        if (finished) throw IllegalStateException("транзакция уже завершена")
        finished = true
        LmdbNative.txnAbort(handle)
    }

    /**
     * Завершение для `use { }`: прерывает незакоммиченную транзакцию.
     *
     * Молчаливый откат выбран намеренно. Если коммит не был вызван явно,
     * значит блок вышел по исключению или забыл про коммит — в обоих случаях
     * записывать изменения нельзя.
     */
    override fun close() {
        if (!finished) {
            finished = true
            LmdbNative.txnAbort(handle)
        }
    }

    internal fun rawHandle(): Long = handle

    internal inline fun <T> checkActive(block: () -> T): T {
        if (finished) throw IllegalStateException("транзакция уже завершена")
        return block()
    }

    override fun toString(): String =
        "LmdbTxn(id=$id, readOnly=$isReadOnly, active=$isActive)"
}
