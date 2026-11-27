package pw.binom.db.klmdb

/**
 * Коды возврата LMDB.
 *
 * ## Почему копия, а не cinterop-константы
 *
 * В native эти числа приходят из C-заголовка через cinterop и в разных
 * версиях Kotlin/Native отображаются то как `Int`, то как `MDB_SUCCESS`, то
 * как `enum`-класс. В JVM-сборке их вообще нет — там JNI отдаёт голый `int`.
 * Один общий список значений делает контракт одинаковым на всех платформах и
 * не тянет C-типы в публичный API.
 *
 * Значения сверены с `lmdb.h` LMDB 1.0.2.
 */
object LmdbResult {
    const val SUCCESS = 0

    /** Ключ не найден. Штатный ответ, а не сбой. */
    const val NOTFOUND = -30798

    /** Ключ уже есть, а операция просила не перезаписывать. */
    const val KEYEXIST = -30799

    /** Страница или ключ повреждены. */
    const val CORRUPTED = -30781

    /** Ошибка ввода-вывода. */
    const val PANIC = -30780

    const val VERSION_MISMATCH = -30794
    const val INVALID_PARAMETER = -30781 - 1
    const val BAD_RSLOT = -30782

    /** Транзакция не помещается в map size — нужно увеличить. */
    const val MAP_FULL = -30792

    /** Слишком много читателей: кончились слоты reader-таблицы. */
    const val READERS_FULL = -30790

    /** База открыта с другими флагами, чем просят. */
    const val INCOMPATIBLE = -30791

    /** Достигнут предел вложенности транзакций. */
    const val BAD_TXN = -30793

    /** Ошибка привязки страницы к отображению. */
    const val BAD_VALSIZE = -30795

    /** Ключ или значение недопустимого размера. */
    const val PAGE_NOTFOUND = -30796

    /** Нет подходящего курсора/страницы. */
    const val BAD_DBI = -30797

    /**
     * Текст ошибки для кода. На native приходит из `mdb_strerror`, на JVM —
     * из того же C-кода через JNI, поэтому формулировки совпадают.
     */
    fun text(rc: Int): String = when (rc) {
        SUCCESS -> "успех"
        NOTFOUND -> "ключ не найден"
        KEYEXIST -> "ключ уже существует"
        MAP_FULL -> "транзакция не помещается в map size — увеличьте размер БД"
        READERS_FULL -> "исчерпаны слоты читателей — увеличьте maxReaders"
        INCOMPATIBLE -> "база открыта с несовместимыми флагами"
        BAD_TXN -> "нарушен порядок транзакций"
        BAD_VALSIZE -> "недопустимый размер ключа или значения"
        BAD_DBI -> "некорректный дескриптор базы"
        CORRUPTED -> "данные повреждены"
        PANIC -> "критическая ошибка ввода-вывода"
        VERSION_MISMATCH -> "файл БД создан другой версией LMDB"
        else -> "код $rc"
    }
}
