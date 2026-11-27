package pw.binom.db.klmdb

/**
 * Реализация [LmdbNative] для JVM через JNI.
 *
 * Чистый проброс: вся логика — в C-шиме, здесь только перевод `Boolean` в
 * `Int`, где C ждёт число. Так поведение native и JVM не может разойтись:
 * обе платформы исполняют один и тот же `lmdb_shim.c`.
 */
internal actual object LmdbNative {

    actual fun version(): String = JvmLmdbNative.version()

    actual fun strError(code: Int): String = JvmLmdbNative.strError(code)

    actual fun mkdirs(path: String): Int = JvmLmdbNative.mkdirs(path)

    actual fun envCreate(): Long = JvmLmdbNative.envCreate()

    actual fun envSetMapSize(env: Long, size: Long): Int =
        JvmLmdbNative.envSetMapSize(env, size)

    actual fun envSetMaxDbs(env: Long, n: Int): Int = JvmLmdbNative.envSetMaxDbs(env, n)

    actual fun envSetMaxReaders(env: Long, n: Int): Int =
        JvmLmdbNative.envSetMaxReaders(env, n)

    actual fun envSetPageSize(env: Long, n: Int): Int = JvmLmdbNative.envSetPageSize(env, n)

    actual fun envOpen(env: Long, path: String, flags: Int, mode: Int): Int =
        JvmLmdbNative.envOpen(env, path, flags, mode)

    actual fun envClose(env: Long) = JvmLmdbNative.envClose(env)

    actual fun envSync(env: Long, force: Boolean): Int = JvmLmdbNative.envSync(env, force)

    actual fun envGetMaxKeySize(env: Long): Int = JvmLmdbNative.envGetMaxKeySize(env)

    actual fun envCopy(env: Long, path: String, compact: Boolean): Int =
        JvmLmdbNative.envCopy(env, path, compact)

    actual fun envStat(env: Long, out: LongArray): Int = JvmLmdbNative.envStat(env, out)

    actual fun envInfo(env: Long, out: LongArray): Int = JvmLmdbNative.envInfo(env, out)

    actual fun stat(txn: Long, dbi: Long, out: LongArray): Int =
        JvmLmdbNative.stat(txn, dbi, out)

    actual fun envGetPath(env: Long): String = JvmLmdbNative.envGetPath(env)

    actual fun txnBegin(env: Long, parent: Long, flags: Int, rc: IntArray): Long =
        JvmLmdbNative.txnBegin(env, parent, flags, rc)

    actual fun txnId(txn: Long): Long = JvmLmdbNative.txnId(txn)

    actual fun txnCommit(txn: Long): Int = JvmLmdbNative.txnCommit(txn)

    actual fun txnAbort(txn: Long) = JvmLmdbNative.txnAbort(txn)

    actual fun txnReset(txn: Long) = JvmLmdbNative.txnReset(txn)

    actual fun txnRenew(txn: Long): Int = JvmLmdbNative.txnRenew(txn)

    actual fun dbiOpen(txn: Long, name: String?, flags: Int, outDbi: LongArray): Int =
        JvmLmdbNative.dbiOpen(txn, name, flags, outDbi)

    actual fun dbiClose(env: Long, dbi: Long) = JvmLmdbNative.dbiClose(env, dbi)

    actual fun drop(txn: Long, dbi: Long, delete: Boolean): Int =
        JvmLmdbNative.drop(txn, dbi, delete)

    actual fun get(txn: Long, dbi: Long, key: ByteArray, outLen: LongArray): Int =
        JvmLmdbNative.get(txn, dbi, key, outLen)

    actual fun put(
        txn: Long,
        dbi: Long,
        key: ByteArray,
        value: ByteArray,
        flags: Int,
    ): Int = JvmLmdbNative.put(txn, dbi, key, value, flags)

    actual fun del(txn: Long, dbi: Long, key: ByteArray, value: ByteArray?): Int =
        JvmLmdbNative.del(txn, dbi, key, value)

    actual fun cursorOpen(txn: Long, dbi: Long, rc: IntArray): Long =
        JvmLmdbNative.cursorOpen(txn, dbi, rc)

    actual fun cursorClose(cursor: Long) = JvmLmdbNative.cursorClose(cursor)

    actual fun cursorRenew(cursor: Long, txn: Long): Int =
        JvmLmdbNative.cursorRenew(cursor, txn)

    actual fun cursorGet(
        cursor: Long,
        op: Int,
        key: ByteArray?,
        value: ByteArray?,
        outLen: LongArray,
    ): Int = JvmLmdbNative.cursorGet(cursor, op, key, value, outLen)

    actual fun cursorCount(cursor: Long): Long = JvmLmdbNative.cursorCount(cursor)

    actual fun cursorPut(cursor: Long, key: ByteArray, value: ByteArray, flags: Int): Int =
        JvmLmdbNative.cursorPut(cursor, key, value, flags)

    actual fun cursorDel(cursor: Long, flags: Int): Int =
        JvmLmdbNative.cursorDel(cursor, flags)

    actual fun outBytes(slot: Int, len: Long): ByteArray = JvmLmdbNative.outBytes(slot, len)
}
