package pw.binom.db.klmdb

/**
 * Константы LMDB, сгенерированные из `third_party/lmdb/lmdb.h`.
 *
 * ## Почему генерируются, а не написаны руками
 *
 * Коды возврата — это отрицательные числа в диапазоне -30799..-30769,
 * и перепутать два соседних значения проще, чем кажется: «ключ не найден»
 * и «транзакция не влезает в map size» различаются одной цифрой, а лечатся
 * совершенно по-разному. Поэтому числа берутся из заголовка скриптом
 * `third_party/lmdb/gen_constants.py`, а не переписываются вручную.
 *
 * ## Зачем вообще копия
 *
 * На native эти же числа приходят через cinterop, на JVM — через JNI как
 * голый `int`. Общий список значений делает контракт одинаковым на всех
 * платформах и не тащит C-типы в публичный API.
 *
 * **Файл сгенерирован. Правки будут перезаписаны.**
 */
object LmdbConstants {
    // ---- Коды возврата.
    const val MDB_VERSION_MINOR = 0
    const val MDB_SUCCESS = 0
    const val MDB_KEYEXIST = -30799
    const val MDB_NOTFOUND = -30798
    const val MDB_PAGE_NOTFOUND = -30797
    const val MDB_CORRUPTED = -30796
    const val MDB_PANIC = -30795
    const val MDB_VERSION_MISMATCH = -30794
    const val MDB_INVALID = -30793
    const val MDB_MAP_FULL = -30792
    const val MDB_DBS_FULL = -30791
    const val MDB_READERS_FULL = -30790
    const val MDB_TLS_FULL = -30789
    const val MDB_TXN_FULL = -30788
    const val MDB_CURSOR_FULL = -30787
    const val MDB_PAGE_FULL = -30786
    const val MDB_MAP_RESIZED = -30785
    const val MDB_INCOMPATIBLE = -30784
    const val MDB_BAD_RSLOT = -30783
    const val MDB_BAD_TXN = -30782
    const val MDB_BAD_VALSIZE = -30781
    const val MDB_BAD_DBI = -30780
    const val MDB_PROBLEM = -30779
    const val MDB_BAD_CHECKSUM = -30778
    const val MDB_CRYPTO_FAIL = -30777
    const val MDB_ENV_ENCRYPTION = -30776
    const val MDB_TXN_PENDING = -30775
    const val MDB_CANT_ROLLBACK = -30774
    const val MDB_DBIS_BUSY = -30773
    const val MDB_SHORT_WRITE = -30772
    const val MDB_ENV_BUSY = -30771
    const val MDB_IS_READONLY = -30770
    const val MDB_ADDR_BUSY = -30769

    // ---- Флаги окружения (mdb_env_open).
    const val MDB_NOSUBDIR = 16384
    const val MDB_NOSYNC = 65536
    const val MDB_RDONLY = 131072
    const val MDB_NOMETASYNC = 262144
    const val MDB_WRITEMAP = 524288
    const val MDB_MAPASYNC = 1048576
    const val MDB_NOTLS = 2097152
    const val MDB_NOLOCK = 4194304
    const val MDB_NORDAHEAD = 8388608
    const val MDB_NOMEMINIT = 16777216
    const val MDB_PREVSNAPSHOT = 33554432
    const val MDB_REMAP_CHUNKS = 67108864

    // ---- Флаги транзакции (mdb_txn_begin).

    // ---- Флаги базы (mdb_dbi_open).
    const val MDB_REVERSEKEY = 2
    const val MDB_DUPSORT = 4
    const val MDB_INTEGERKEY = 8
    const val MDB_DUPFIXED = 16
    const val MDB_INTEGERDUP = 32
    const val MDB_REVERSEDUP = 64
    const val MDB_CREATE = 262144

    // ---- Флаги записи (mdb_put / mdb_cursor_put).
    const val MDB_NOOVERWRITE = 16
    const val MDB_NODUPDATA = 32
    const val MDB_CURRENT = 64
    const val MDB_RESERVE = 65536
    const val MDB_APPEND = 131072
    const val MDB_APPENDDUP = 262144
    const val MDB_MULTIPLE = 524288

    // ---- Операции курсора (mdb_cursor_get).
    const val MDB_FIRST = 0
    const val MDB_FIRST_DUP = 1
    const val MDB_GET_BOTH = 2
    const val MDB_GET_BOTH_RANGE = 3
    const val MDB_GET_CURRENT = 4
    const val MDB_GET_MULTIPLE = 5
    const val MDB_LAST = 6
    const val MDB_LAST_DUP = 7
    const val MDB_NEXT = 8
    const val MDB_NEXT_DUP = 9
    const val MDB_NEXT_MULTIPLE = 10
    const val MDB_NEXT_NODUP = 11
    const val MDB_PREV = 12
    const val MDB_PREV_DUP = 13
    const val MDB_PREV_NODUP = 14
    const val MDB_SET = 15
    const val MDB_SET_KEY = 16
    const val MDB_SET_RANGE = 17
    const val MDB_PREV_MULTIPLE = 18

    // ---- Флаги копирования (mdb_env_copy2).
}
