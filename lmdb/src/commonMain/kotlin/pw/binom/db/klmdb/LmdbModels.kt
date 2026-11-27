package pw.binom.db.klmdb

/**
 * Слоты thread-local буферов C-слоя.
 *
 * C-сторона складывает результат в один из них и отдаёт только длину: так
 * чтение строки не требует ни `malloc` на каждый вызов, ни удержания
 * указателя на стороне Kotlin. Данные живут до следующего вызова в том же
 * потоке — копировать нужно сразу.
 */
internal object LmdbSlot {
    const val KEY = 0
    const val VALUE = 1
    const val TEXT = 2
}

/**
 * Пара ключ-значение, какой её отдаёт курсор или чтение.
 *
 * `ByteArray`, а не `String`: LMDB — хранилище байтов, и ключом может быть
 * что угодно: сериализованный объект, big-endian число, составной ключ.
 * Строковые удобства живут отдельно ([LmdbDatabase.getString] и подобные),
 * чтобы не навязывать кодировку тем, кому она не нужна.
 */
class LmdbEntry(
    val key: ByteArray,
    val value: ByteArray,
) {
    override fun toString(): String = "LmdbEntry(key=${key.size}б, value=${value.size}б)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LmdbEntry) return false
        return key.contentEquals(other.key) && value.contentEquals(other.value)
    }

    override fun hashCode(): Int = 31 * key.contentHashCode() + value.contentHashCode()
}

/**
 * Сведения об окружении — снимок на момент вызова.
 *
 * Отдельный value-класс, потому что это не живое состояние: LMDB отдаёт
 * счётчики по запросу, и держать их «актуальными» нельзя.
 */
data class LmdbEnvInfo(
    /** Зарезервированный размер отображения (потолок БД). */
    val mapSize: Long,
    /** Номер последней использованной страницы. */
    val lastPage: Long,
    /** Идентификатор последней закоммиченной транзакции. */
    val lastTxnId: Long,
    /** Слотов читателей в таблице. */
    val maxReaders: Int,
    /** Сколько слотов занято прямо сейчас. */
    val numReaders: Int,
)

/**
 * Статистика B-дерева.
 *
 * [entries] — число записей, и это единственный честный способ узнать размер
 * базы: `mdb_stat` идёт по дереву, а не по файлу, поэтому удалённые записи
 * в счёт не попадают (в отличие от размера файла).
 */
data class LmdbStat(
    val pageSize: Int,
    val depth: Int,
    val branchPages: Long,
    val leafPages: Long,
    val overflowPages: Long,
    val entries: Long,
) {
    /** Всего страниц — служебная метрика для оценки фрагментации. */
    val totalPages: Long get() = branchPages + leafPages + overflowPages
}
