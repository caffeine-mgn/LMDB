package pw.binom.db.klmdb

/**
 * Низкоуровневый доступ к C-слою. Реализация — своя на каждой платформе.
 *
 * ## Почему expect/actual, а не интерфейс
 *
 * Это не точка расширения: реализация ровно одна на платформу (`native` через
 * cinterop, `jvm`/`android` через JNI), и подменять её снаружи нечем и незачем.
 * Интерфейс добавил бы виртуальный вызов на каждый `mdb_get` — в KV-хранилище
 * это самый горячий путь.
 *
 * ## Почему хендлы — `Long`
 *
 * Указатели C не должны протекать в Kotlin: на native это `CPointer`, на JVM
 * его нет вовсе. `Long` одинаково вмещает указатель на всех наших таргетах
 * (включая 32-битные) и не требует `@OptIn(ExperimentalForeignApi::class)` в
 * вызывающем коде.
 *
 * ## Почему байты идут через слоты, а не через `ByteArray` в обе стороны
 *
 * `mdb_get` отдаёт указатель внутрь отображённого файла; копировать его в
 * Kotlin нужно сразу, но возвращать `ByteArray` из каждого вызова — это
 * аллокация на строку. C-сторона складывает данные в thread-local буфер и
 * отдаёт длину; Kotlin забирает указатель и копирует. Ноль `malloc` на
 * строку, и указатель наружу не выходит.
 */
internal expect object LmdbNative {

    // ---- общее

    fun version(): String
    fun strError(code: Int): String

    /** Рекурсивно создать каталог. 0 — успех, иначе errno. */
    fun mkdirs(path: String): Int

    // ---- окружение

    /** Хендл окружения или 0 при ошибке. */
    fun envCreate(): Long
    fun envSetMapSize(env: Long, size: Long): Int
    fun envSetMaxDbs(env: Long, n: Int): Int
    fun envSetMaxReaders(env: Long, n: Int): Int
    fun envSetPageSize(env: Long, n: Int): Int
    fun envOpen(env: Long, path: String, flags: Int, mode: Int): Int
    fun envClose(env: Long)
    fun envSync(env: Long, force: Boolean): Int
    fun envGetMaxKeySize(env: Long): Int
    fun envCopy(env: Long, path: String, compact: Boolean): Int

    /** Заполняет [out] (6 элементов) и возвращает код. */
    fun envStat(env: Long, out: LongArray): Int

    /** Заполняет [out] (5 элементов) и возвращает код. */
    fun envInfo(env: Long, out: LongArray): Int

    /**
     * Статистика конкретной базы: `[psize, depth, branch, leaf, overflow, entries]`.
     *
     * Отдельно от [envStat]: метастраница окружения знает только о главной
     * базе, у именованной своё B-дерево и свой счётчик записей.
     */
    fun stat(txn: Long, dbi: Long, out: LongArray): Int

    fun envGetPath(env: Long): String

    // ---- транзакции

    /** Хендл транзакции или 0; код ошибки — в `rc[0]`. */
    fun txnBegin(env: Long, parent: Long, flags: Int, rc: IntArray): Long
    fun txnId(txn: Long): Long
    fun txnCommit(txn: Long): Int
    fun txnAbort(txn: Long)
    fun txnReset(txn: Long)
    fun txnRenew(txn: Long): Int

    // ---- базы

    /** dbi кладётся в `outDbi[0]`; возвращает код. */
    fun dbiOpen(txn: Long, name: String?, flags: Int, outDbi: LongArray): Int
    fun dbiClose(env: Long, dbi: Long)
    fun drop(txn: Long, dbi: Long, delete: Boolean): Int

    // ---- ключ-значение

    /** Читает значение; `NOTFOUND` — штатный код. Длина — в `outLen[0]`. */
    fun get(txn: Long, dbi: Long, key: ByteArray, outLen: LongArray): Int

    fun put(txn: Long, dbi: Long, key: ByteArray, value: ByteArray, flags: Int): Int

    /** `value == null` — удалить ключ со всеми дублями. */
    fun del(txn: Long, dbi: Long, key: ByteArray, value: ByteArray?): Int

    // ---- курсоры

    /** Хендл курсора или 0; код — в `rc[0]`. */
    fun cursorOpen(txn: Long, dbi: Long, rc: IntArray): Long
    fun cursorClose(cursor: Long)
    fun cursorRenew(cursor: Long, txn: Long): Int

    /**
     * Позиционирует курсор.
     *
     * [key] и [value] нужны только для операций `SET`, `SET_KEY`, `SET_RANGE`,
     * `GET_BOTH`, `GET_BOTH_RANGE`. Результат: `outLen[0]` — длина ключа,
     * `outLen[1]` — длина значения.
     */
    fun cursorGet(
        cursor: Long,
        op: Int,
        key: ByteArray?,
        value: ByteArray?,
        outLen: LongArray,
    ): Int

    fun cursorCount(cursor: Long): Long
    fun cursorPut(cursor: Long, key: ByteArray, value: ByteArray, flags: Int): Int
    fun cursorDel(cursor: Long, flags: Int): Int

    // ---- данные из thread-local слотов

    /** Копия данных из слота. Указатель живёт до следующего вызова в потоке. */
    fun outBytes(slot: Int, len: Long): ByteArray
}
