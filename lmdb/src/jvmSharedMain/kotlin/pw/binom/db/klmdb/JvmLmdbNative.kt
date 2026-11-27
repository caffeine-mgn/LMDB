package pw.binom.db.klmdb

/**
 * JNI-точки входа, по одной на функцию C-шима.
 *
 * ## Почему `object` с `external`, а не `System.loadLibrary` в каждом классе
 *
 * Загрузка библиотеки — один раз на процесс, и она должна произойти до первого
 * `external`-вызова. `init` этого объекта срабатывает при первом обращении,
 * то есть ровно тогда, когда нужно, и не раньше.
 *
 * ## Почему имена методов не совпадают с C-функциями
 *
 * Имена JNI-функций в `klmdb_jni.c` выводятся из имени класса и метода
 * (`Java_pw_binom_db_klmdb_JvmLmdbNative_envCreate`). Переименование метода
 * здесь без правки C — `UnsatisfiedLinkError` в рантайме, а не ошибка
 * компиляции. Это единственное место в библиотеке, где такое возможно.
 */
internal object JvmLmdbNative {

    init {
        NativeLibraryLoader.load()
    }

    external fun version(): String
    external fun strError(code: Int): String
    external fun mkdirs(path: String): Int

    external fun envCreate(): Long
    external fun envSetMapSize(env: Long, size: Long): Int
    external fun envSetMaxDbs(env: Long, n: Int): Int
    external fun envSetMaxReaders(env: Long, n: Int): Int
    external fun envSetPageSize(env: Long, n: Int): Int
    external fun envOpen(env: Long, path: String, flags: Int, mode: Int): Int
    external fun envClose(env: Long)
    external fun envSync(env: Long, force: Boolean): Int
    external fun envGetMaxKeySize(env: Long): Int
    external fun envCopy(env: Long, path: String, compact: Boolean): Int
    external fun envStat(env: Long, out: LongArray): Int
    external fun envInfo(env: Long, out: LongArray): Int
    external fun envGetPath(env: Long): String
    external fun stat(txn: Long, dbi: Long, out: LongArray): Int

    external fun txnBegin(env: Long, parent: Long, flags: Int, rcOut: IntArray): Long
    external fun txnId(txn: Long): Long
    external fun txnCommit(txn: Long): Int
    external fun txnAbort(txn: Long)
    external fun txnReset(txn: Long)
    external fun txnRenew(txn: Long): Int

    external fun dbiOpen(txn: Long, name: String?, flags: Int, outDbi: LongArray): Int
    external fun dbiClose(env: Long, dbi: Long)
    external fun drop(txn: Long, dbi: Long, delete: Boolean): Int

    external fun get(txn: Long, dbi: Long, key: ByteArray, outLen: LongArray): Int
    external fun put(txn: Long, dbi: Long, key: ByteArray, value: ByteArray, flags: Int): Int
    external fun del(txn: Long, dbi: Long, key: ByteArray, value: ByteArray?): Int

    external fun cursorOpen(txn: Long, dbi: Long, rcOut: IntArray): Long
    external fun cursorClose(cursor: Long)
    external fun cursorRenew(cursor: Long, txn: Long): Int
    external fun cursorGet(
        cursor: Long,
        op: Int,
        key: ByteArray?,
        value: ByteArray?,
        outLen: LongArray,
    ): Int

    external fun cursorCount(cursor: Long): Long
    external fun cursorPut(cursor: Long, key: ByteArray, value: ByteArray, flags: Int): Int
    external fun cursorDel(cursor: Long, flags: Int): Int

    external fun outBytes(slot: Int, len: Long): ByteArray
}
