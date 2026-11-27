@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pw.binom.db.klmdb

// Wildcard обязателен: `.value` у CVariable, оператор `[]` на CPointer и
// `pointed` — это extension-функции kotlinx.cinterop, которые не видны при
// поштучном импорте. Прямые импорты ниже нужны только для типов, которые
// используются в подписях.
import kotlinx.cinterop.*
import pw.binom.db.klmdb.internal.klmdb_cursor_close
import pw.binom.db.klmdb.internal.klmdb_cursor_count
import pw.binom.db.klmdb.internal.klmdb_cursor_del
import pw.binom.db.klmdb.internal.klmdb_cursor_get
import pw.binom.db.klmdb.internal.klmdb_cursor_open
import pw.binom.db.klmdb.internal.klmdb_cursor_put
import pw.binom.db.klmdb.internal.klmdb_cursor_renew
import pw.binom.db.klmdb.internal.klmdb_dbi_close
import pw.binom.db.klmdb.internal.klmdb_dbi_open
import pw.binom.db.klmdb.internal.klmdb_del
import pw.binom.db.klmdb.internal.klmdb_drop
import pw.binom.db.klmdb.internal.klmdb_env_close
import pw.binom.db.klmdb.internal.klmdb_env_copy
import pw.binom.db.klmdb.internal.klmdb_env_create
import pw.binom.db.klmdb.internal.klmdb_env_get_maxkeysize
import pw.binom.db.klmdb.internal.klmdb_env_get_path
import pw.binom.db.klmdb.internal.klmdb_env_info
import pw.binom.db.klmdb.internal.klmdb_env_open
import pw.binom.db.klmdb.internal.klmdb_env_set_flags
import pw.binom.db.klmdb.internal.klmdb_env_set_mapsize
import pw.binom.db.klmdb.internal.klmdb_env_set_maxdbs
import pw.binom.db.klmdb.internal.klmdb_env_set_maxreaders
import pw.binom.db.klmdb.internal.klmdb_env_set_pagesize
import pw.binom.db.klmdb.internal.klmdb_env_stat
import pw.binom.db.klmdb.internal.klmdb_env_sync
import pw.binom.db.klmdb.internal.klmdb_get
import pw.binom.db.klmdb.internal.klmdb_mkdirs
import pw.binom.db.klmdb.internal.klmdb_out_ptr
import pw.binom.db.klmdb.internal.klmdb_put
import pw.binom.db.klmdb.internal.klmdb_stat
import pw.binom.db.klmdb.internal.klmdb_strerror
import pw.binom.db.klmdb.internal.klmdb_txn_abort
import pw.binom.db.klmdb.internal.klmdb_txn_begin
import pw.binom.db.klmdb.internal.klmdb_txn_commit
import pw.binom.db.klmdb.internal.klmdb_txn_id
import pw.binom.db.klmdb.internal.klmdb_txn_renew
import pw.binom.db.klmdb.internal.klmdb_txn_reset
import pw.binom.db.klmdb.internal.klmdb_version

/**
 * Реализация [LmdbNative] для Kotlin/Native через cinterop.
 *
 * ## Что здесь происходит
 *
 * C-шим (`third_party/lmdb/lmdb_shim.c`) линкуется статически в каждый
 * native-бинарник, cinterop генерирует по нему Kotlin-объявления. Все
 * указатели ходят как `Long`; `CPointer` живёт только внутри этого файла.
 *
 * ## Почему `memScoped` в каждом вызове
 *
 * Out-параметры C (`long long*`, `int*`) требуют выделенной памяти. `IntArray`
 * и `LongArray` из Kotlin в C-указатель не превращаются напрямую, поэтому
 * выделяем в `memScoped` (это bump-allocator в стеке — дешевле `malloc`)
 * и копируем обратно. Для массивов из 1-6 элементов это единственный
 * разумный путь.
 *
 * ## Почему строки конвертируются в C-строки каждый раз
 *
 * `cstr` выделяет память под NUL-терминированную строку. Пути и имена баз
 * передаются редко (открытие окружения, открытие базы) — не горячий путь.
 */
internal actual object LmdbNative {

    // ---- общее

    actual fun version(): String = klmdb_version()?.toKString() ?: "unknown"

    actual fun strError(code: Int): String = klmdb_strerror(code)?.toKString() ?: "код $code"

    actual fun mkdirs(path: String): Int = klmdb_mkdirs(path).toInt()

    // ---- окружение

    actual fun envCreate(): Long = klmdb_env_create()

    actual fun envSetMapSize(env: Long, size: Long): Int = klmdb_env_set_mapsize(env, size)

    actual fun envSetMaxDbs(env: Long, n: Int): Int = klmdb_env_set_maxdbs(env, n.convert())

    actual fun envSetMaxReaders(env: Long, n: Int): Int =
        klmdb_env_set_maxreaders(env, n.convert())

    actual fun envSetPageSize(env: Long, n: Int): Int =
        klmdb_env_set_pagesize(env, n.convert())

    actual fun envOpen(env: Long, path: String, flags: Int, mode: Int): Int =
        klmdb_env_open(env, path, flags.convert(), mode.convert())

    actual fun envClose(env: Long) = klmdb_env_close(env)

    actual fun envSync(env: Long, force: Boolean): Int =
        klmdb_env_sync(env, if (force) 1 else 0)

    actual fun envGetMaxKeySize(env: Long): Int = klmdb_env_get_maxkeysize(env)

    actual fun envCopy(env: Long, path: String, compact: Boolean): Int =
        klmdb_env_copy(env, path, if (compact) 1 else 0)

    actual fun envStat(env: Long, out: LongArray): Int = memScoped {
        val buf = allocArray<LongVar>(6)
        val rc = klmdb_env_stat(env, buf)
        for (i in 0 until 6) out[i] = buf[i]
        rc
    }

    actual fun envInfo(env: Long, out: LongArray): Int = memScoped {
        val buf = allocArray<LongVar>(5)
        val rc = klmdb_env_info(env, buf)
        for (i in 0 until 5) out[i] = buf[i]
        rc
    }

    actual fun stat(txn: Long, dbi: Long, out: LongArray): Int = memScoped {
        val buf = allocArray<LongVar>(6)
        val rc = klmdb_stat(txn, dbi, buf)
        for (i in 0 until 6) out[i] = buf[i]
        rc
    }

    actual fun envGetPath(env: Long): String = memScoped {
        val len = alloc<LongVar>()
        val ptr = klmdb_env_get_path(env, len.ptr)
        if (ptr == null || len.value <= 0) "" else readSlot(ptr, len.value)
            .decodeToString()
    }

    // ---- транзакции

    actual fun txnBegin(env: Long, parent: Long, flags: Int, rc: IntArray): Long = memScoped {
        val code = alloc<IntVar>()
        val h = klmdb_txn_begin(env, parent, flags.convert(), code.ptr)
        rc[0] = code.value
        h
    }

    actual fun txnId(txn: Long): Long = klmdb_txn_id(txn)

    actual fun txnCommit(txn: Long): Int = klmdb_txn_commit(txn)

    actual fun txnAbort(txn: Long) = klmdb_txn_abort(txn)

    actual fun txnReset(txn: Long) = klmdb_txn_reset(txn)

    actual fun txnRenew(txn: Long): Int = klmdb_txn_renew(txn)

    // ---- базы

    actual fun dbiOpen(txn: Long, name: String?, flags: Int, outDbi: LongArray): Int = memScoped {
        val buf = allocArray<LongVar>(1)
        val rc = klmdb_dbi_open(txn, name, flags.convert(), buf)
        outDbi[0] = buf[0]
        rc
    }

    actual fun dbiClose(env: Long, dbi: Long) = klmdb_dbi_close(env, dbi)

    actual fun drop(txn: Long, dbi: Long, delete: Boolean): Int =
        klmdb_drop(txn, dbi, if (delete) 1 else 0)

    // ---- ключ-значение

    actual fun get(txn: Long, dbi: Long, key: ByteArray, outLen: LongArray): Int = memScoped {
        val len = alloc<LongVar>()
        val rc = if (key.isEmpty()) {
            klmdb_get(txn, dbi, null, 0, len.ptr)
        } else {
            key.usePinned { pinned ->
                klmdb_get(txn, dbi, pinned.addressOf(0), key.size.convert(), len.ptr)
            }
        }
        outLen[0] = len.value
        rc
    }

    actual fun put(txn: Long, dbi: Long, key: ByteArray, value: ByteArray, flags: Int): Int =
        withTwoBuffers(key, value) { kp, klen, vp, vlen ->
            klmdb_put(txn, dbi, kp, klen, vp, vlen, flags.convert())
        }

    actual fun del(txn: Long, dbi: Long, key: ByteArray, value: ByteArray?): Int {
        if (key.isEmpty()) return LmdbResult.INVALID_PARAMETER
        return if (value == null) {
            key.usePinned { kp ->
                klmdb_del(txn, dbi, kp.addressOf(0), key.size.convert(), null, 0)
            }
        } else {
            withTwoBuffers(key, value) { kp, klen, vp, vlen ->
                klmdb_del(txn, dbi, kp, klen, vp, vlen)
            }
        }
    }

    // ---- курсоры

    actual fun cursorOpen(txn: Long, dbi: Long, rc: IntArray): Long = memScoped {
        val code = alloc<IntVar>()
        val h = klmdb_cursor_open(txn, dbi, code.ptr)
        rc[0] = code.value
        h
    }

    actual fun cursorClose(cursor: Long) = klmdb_cursor_close(cursor)

    actual fun cursorRenew(cursor: Long, txn: Long): Int = klmdb_cursor_renew(cursor, txn)

    actual fun cursorGet(
        cursor: Long,
        op: Int,
        key: ByteArray?,
        value: ByteArray?,
        outLen: LongArray,
    ): Int = memScoped {
        val klen = alloc<LongVar>()
        val vlen = alloc<LongVar>()
        val rc = when {
            key != null && value != null -> withTwoBuffers(key, value) { kp, kl, vp, vl ->
                klmdb_cursor_get(cursor, op, kp, kl, vp, vl, klen.ptr, vlen.ptr)
            }

            key != null -> key.usePinned { kp ->
                klmdb_cursor_get(
                    cursor, op, kp.addressOf(0), key.size.convert(),
                    null, 0, klen.ptr, vlen.ptr,
                )
            }

            else -> klmdb_cursor_get(cursor, op, null, 0, null, 0, klen.ptr, vlen.ptr)
        }
        outLen[0] = klen.value
        outLen[1] = vlen.value
        rc
    }

    actual fun cursorCount(cursor: Long): Long = klmdb_cursor_count(cursor)

    actual fun cursorPut(cursor: Long, key: ByteArray, value: ByteArray, flags: Int): Int =
        withTwoBuffers(key, value) { kp, klen, vp, vlen ->
            klmdb_cursor_put(cursor, kp, klen, vp, vlen, flags.convert())
        }

    actual fun cursorDel(cursor: Long, flags: Int): Int =
        klmdb_cursor_del(cursor, flags.convert())

    // ---- слоты

    actual fun outBytes(slot: Int, len: Long): ByteArray {
        if (len <= 0) return ByteArray(0)
        val ptr = klmdb_out_ptr(slot) ?: return ByteArray(0)
        return readSlot(ptr, len)
    }

    // ------------------------------------------------------------ помощники

    /**
     * Прочитать `len` байт из C-указателя.
     *
     * Шим отдаёт `const unsigned char *`, что для cinterop — `CPointer<UByteVar>`.
     * Читаем как unsigned и складываем в `ByteArray` без reinterpret-хаков:
     * `UByte.toByte()` — точное побитовое преобразование, а не арифметическое.
     */
    private fun readSlot(ptr: CPointer<UByteVar>?, len: Long): ByteArray {
        if (ptr == null || len <= 0) return ByteArray(0)
        val out = ByteArray(len.toInt())
        for (i in out.indices) {
            out[i] = ptr[i].toByte()
        }
        return out
    }

    /**
     * Два `ByteArray` в C-вызове одновременно.
     *
     * `usePinned` нельзя вложить «в лоб» так, чтобы оба указателя были живы в
     * момент вызова: `interop` сразу запрещает... на самом деле разрешает, но
     * требует, чтобы оба были закреплены до вызова — поэтому вложенность и
     * нужна. Внутренний блок получает валидные `addressOf(0)` обоих буферов.
     */
    private inline fun <R> withTwoBuffers(
        a: ByteArray,
        b: ByteArray,
        block: (CPointer<ByteVar>?, Long, CPointer<ByteVar>?, Long) -> R,
    ): R {
        if (a.isEmpty() || b.isEmpty()) {
            // Пустые буферы не закрепить: addressOf(0) на пустом массиве —
            // ошибка. Для C это значит «передай NULL и нулевую длину».
            return if (a.isEmpty() && b.isEmpty()) {
                block(null, 0, null, 0)
            } else if (a.isEmpty()) {
                b.usePinned { pb ->
                    block(null, 0, pb.addressOf(0), b.size.convert())
                }
            } else {
                a.usePinned { pa ->
                    block(pa.addressOf(0), a.size.convert(), null, 0)
                }
            }
        }
        return a.usePinned { pa ->
            b.usePinned { pb ->
                block(
                    pa.addressOf(0), a.size.convert(),
                    pb.addressOf(0), b.size.convert(),
                )
            }
        }
    }
}
