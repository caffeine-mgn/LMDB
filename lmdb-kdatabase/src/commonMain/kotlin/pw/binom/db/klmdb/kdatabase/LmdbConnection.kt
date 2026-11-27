package pw.binom.db.klmdb.kdatabase

import pw.binom.db.ColumnType
import pw.binom.db.Connection
import pw.binom.db.DatabaseEngine
import pw.binom.db.DatabaseInfo
import pw.binom.db.LockStrategy
import pw.binom.db.PreparedStatement
import pw.binom.db.ResultSet
import pw.binom.db.SqlDialect
import pw.binom.db.TransactionMode
import pw.binom.db.klmdb.LmdbEnv
import pw.binom.db.klmdb.LmdbException
import pw.binom.db.klmdb.LmdbTxn
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * LMDB как `Connection` из `kdatabase` — **без SQL**.
 *
 * ## Что здесь честно, а что нет
 *
 * `kdatabase` определяет `Connection` как SQL-контракт: `prepare(sql)`,
 * `ResultSet.columns`, `ColumnType`. У LMDB нет ни SQL, ни колонок, ни типов —
 * есть байтовые ключи и значения.
 *
 * Притворяться, что LMDB понимает SQL, — значит отдать потребителю драйвер,
 * который падает на первом же `SELECT`. Поэтому:
 *
 * * **поддержано** — транзакции, `executeUpdate` для служебных нужд пула,
 *   `dbInfo` (чтобы пул и ORM знали, с чем имеют дело);
 * * **не поддержано** — `prepare(sql)`: бросает с внятным сообщением.
 *
 * ## Как тогда работает ORM
 *
 * `lmdb-korm` **не** использует этот класс. Он работает напрямую через
 * [LmdbTableStore] и генерирует не SQL, а операции над хранилищем. Этот
 * фасад существует для двух вещей: (1) пул `kdatabase` умеет их
 * переиспользовать, (2) потребитель, у которого код написан на `Connection`,
 * получает явную ошибку вместо тихой порчи данных.
 *
 * ## Один писатель
 *
 * У LMDB одна пишущая транзакция на окружение. `Connection` из `kdatabase`
 * рассчитан на пул из многих соединений — для LMDB это значит
 * `maxConnections = 1` на запись. Пул с большим числом писателей здесь
 * бессмыслен: они выстроятся в очередь внутри LMDB.
 */
class LmdbConnection internal constructor(
    val environment: LmdbEnv,
    private val registry: DbRegistry,
) : Connection {

    private var closed = false
    private var currentTxn: LmdbTxn? = null
    private var mode: TransactionMode = TransactionMode.SERIALIZABLE

    override val isClosed: Boolean get() = closed

    /**
     * `dbInfo` для пула и ORM.
     *
     * `engine = SQLITE` — единственное разумное значение из существующего
     * перечисления: LMDB так же встроена и локальна. Отдельного `LMDB` в
     * `DatabaseEngine` нет, и добавлять его — правка чужого репозитория;
     * диалект всё равно определяется по `lockStrategy`, а не по имени.
     */
    override val dbInfo: DatabaseInfo = object : DatabaseInfo {
        override val engine: DatabaseEngine = DatabaseEngine.SQLITE
        override val tableNameQuotesStart: String = "\""
        override val tableNameQuotesEnd: String = "\""

        /**
         * LMDB блокирует запись на уровне транзакции: пока идёт пишущая
         * транзакция, вторая не начнётся. Это ровно [LockStrategy.TRANSACTION_LOCK],
         * и ORM по нему не станет добавлять `FOR UPDATE` (которого нет).
         */
        override val lockStrategy: LockStrategy = LockStrategy.TRANSACTION_LOCK

        override val dialect: SqlDialect = object : SqlDialect {
            override fun forUpdateClause(): String = ""
            override val lockStrategy: LockStrategy = LockStrategy.TRANSACTION_LOCK
        }
    }

    override val isReadyForQuery: Boolean get() = !closed && currentTxn == null

    override val transactionMode: TransactionMode get() = mode

    override val isInTransaction: Boolean get() = currentTxn?.isActive == true

    override suspend fun setTransactionMode(mode: TransactionMode) {
        // У LMDB ровно один уровень изоляции — сериализуемый снимок. Другой
        // запросить нельзя, и делать вид, что применили, нечестно.
        if (mode != TransactionMode.SERIALIZABLE && mode != TransactionMode.READ_COMMITTED) {
            throw UnsupportedOperationException(
                "LMDB поддерживает только SERIALIZABLE-снимок; запрошен $mode",
            )
        }
        this.mode = mode
    }

    override suspend fun beginTransaction() {
        checkOpen()
        if (currentTxn != null) {
            throw IllegalStateException("транзакция уже открыта")
        }
        currentTxn = environment.begin(readOnly = false)
    }

    override suspend fun commit() {
        checkOpen()
        val txn = currentTxn ?: throw IllegalStateException("нет открытой транзакции")
        currentTxn = null
        txn.commit()
    }

    override suspend fun rollback() {
        checkOpen()
        val txn = currentTxn ?: throw IllegalStateException("нет открытой транзакции")
        currentTxn = null
        txn.abort()
    }

    /**
     * SQL не поддерживается — и это заявлено явно.
     *
     * Сообщение объясняет, что делать вместо: работать через [LmdbTableStore]
     * или `lmdb-korm`. Молчаливое `UnsupportedOperationException()` без текста
     * заставило бы человека читать исходники драйвера.
     */
    override suspend fun prepare(sql: String): PreparedStatement {
        checkOpen()
        throw UnsupportedOperationException(
            "LMDB не исполняет SQL: это хранилище ключ-значение. " +
                "Запрос был: ${sql.take(120)}. " +
                "Используйте pw.binom.db.klmdb.kdatabase.LmdbTableStore для прямых " +
                "операций или модуль lmdb-korm для ORM.",
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        // Незакоммиченная транзакция откатывается: молчаливый коммит при
        // закрытии соединения — это способ записать то, что писать не хотели.
        currentTxn?.let { runCatching { it.abort() } }
        currentTxn = null
    }

    /** Текущая транзакция для операций хранилища. `null` — её нет. */
    internal fun activeTxn(): LmdbTxn? = currentTxn

    /** Хранилище таблицы в этом соединении. */
    fun table(name: String): LmdbTableStore = LmdbTableStore(environment, registry, name)

    private fun checkOpen() {
        if (closed) throw IllegalStateException("соединение закрыто")
    }
}

/**
 * Фабрика соединений для пула `kdatabase`.
 *
 * Пул вызывает [open] лениво — при первом реальном запросе, а не в
 * конструкторе. Все соединения делят одно [LmdbEnv]: это не «пул соединений»
 * в смысле сетевой БД, а набор фасадов над одним окружением.
 *
 * ⚠️ У LMDB **один писатель** на окружение. Пул с `maxConnections > 1` не даст
 * параллельной записи: транзакции выстроятся в очередь внутри LMDB. Смысл
 * иметь несколько соединений — только в параллельных читателях, которых LMDB
 * не блокирует.
 */
class LmdbConnectionFactory(
    private val env: LmdbEnv,
) : pw.binom.db.pool.ConnectionFactory {

    private val registry = DbRegistry(env)

    override suspend fun open(): Connection = LmdbConnection(env, registry)
}
