package pw.binom.db.klmdb

/**
 * Окружение LMDB — корневой объект, владеющий файлами БД.
 *
 * ## Что такое окружение
 *
 * В LMDB всё живёт внутри окружения: каталог (или файл) с данными, файл
 * блокировки и общая память со слотами читателей. Транзакции, базы и курсоры
 * принадлежат окружению и без него не существуют.
 *
 * ## Один писатель
 *
 * LMDB допускает **одну** пишущую транзакцию на окружение в любой момент
 * времени и сколько угодно читающих. Это не ограничение реализации, а
 * устройство: писатель копирует страницы (copy-on-write), и параллельный
 * писатель сломал бы согласованность. Поэтому `write { }` сериализуется
 * самим LMDB — блокировка берётся на `mdb_txn_begin`, а не нами.
 *
 * Читатели при этом не блокируются никогда: они видят снимок на момент
 * начала своей транзакции. Отсюда правило: **долгие чтения — это не «дёшево»,
 * это удержание старого снимка**, из-за которого файл не может переиспользовать
 * освобождённые страницы.
 *
 * ## Потоки
 *
 * Экземпляр можно использовать из нескольких потоков: все операции LMDB
 * потокобезопасны (защищены своей блокировкой внутри). Ограничение одно —
 * пишущая транзакция одна, и она привязана к потоку, который её начал.
 * Для корутин включён `noTls`, иначе слот читателя залипает за потоком
 * диспетчера и «переезд» транзакции между потоками ломает её.
 */
class LmdbEnv private constructor(
    /**
     * Параметры окружения.
     *
     * `internal`, а не публичное: снаружи их передают аргументами в
     * [open], и объект-носитель потребителю не нужен. Держим его только для
     * [toString] и диагностики.
     */
    internal val config: LmdbConfig,
    private val handle: Long,
) : AutoCloseable {

    private var closed = false

    /**
     * Кэш открытых баз по имени.
     *
     * `mdb_dbi_open` внутри LMDB тоже кэширует, но каждый вызов — это поиск
     * под блокировкой; держать результат в Kotlin дешевле. Ключ `""` — главная
     * база (`null` в публичном API), потому что `null` в `MutableMap` годится,
     * но нечитаемо.
     */
    private val openDatabases = mutableMapOf<String, LmdbDatabase>()

    /** Открыто ли окружение. После [close] любые операции бросают. */
    val isOpen: Boolean get() = !closed

    /** Размер ключа, допустимый в этом окружении (в байтах). */
    val maxKeySize: Int get() = checkOpen { LmdbNative.envGetMaxKeySize(handle) }

    /** Путь окружения, как его видит LMDB. */
    val path: String get() = checkOpen { LmdbNative.envGetPath(handle) }

    /** Снимок счётчиков: размер карты, номер последней транзакции, читатели. */
    fun info(): LmdbEnvInfo = checkOpen {
        val out = LongArray(5)
        val rc = LmdbNative.envInfo(handle, out)
        if (rc != LmdbResult.SUCCESS) throw fail(rc, "env_info")
        LmdbEnvInfo(
            mapSize = out[0],
            lastPage = out[1],
            lastTxnId = out[2],
            maxReaders = out[3].toInt(),
            numReaders = out[4].toInt(),
        )
    }

    /** Статистика главного B-дерева. */
    fun stat(): LmdbStat = checkOpen {
        val out = LongArray(6)
        val rc = LmdbNative.envStat(handle, out)
        if (rc != LmdbResult.SUCCESS) throw fail(rc, "env_stat")
        LmdbStat(
            pageSize = out[0].toInt(),
            depth = out[1].toInt(),
            branchPages = out[2],
            leafPages = out[3],
            overflowPages = out[4],
            entries = out[5],
        )
    }

    /**
     * Сбросить данные на диск.
     *
     * [force] = `false` пропускается, если нечего сбрасывать — дешёвый вызов
     * для периодического «проталкивания». `true` сбрасывает всегда, даже под
     * `MDB_NOSYNC` (последний коммит всё равно окажется на диске).
     */
    fun sync(force: Boolean = false) = checkOpen {
        val rc = LmdbNative.envSync(handle, force)
        if (rc != LmdbResult.SUCCESS) throw fail(rc, "env_sync")
    }

    /**
     * Горячая резервная копия в [path].
     *
     * [compact] убирает «дыры» (страницы, освобождённые удалениями), поэтому
     * компактная копия может быть в разы меньше. Делается пишущей транзакцией
     * внутри LMDB — читатели не блокируются, приложение продолжает работать.
     */
    fun copyTo(path: String, compact: Boolean = true) = checkOpen {
        val rc = LmdbNative.envCopy(handle, path, compact)
        if (rc != LmdbResult.SUCCESS) throw fail(rc, "env_copy")
    }

    // ------------------------------------------------------------ базы

    /**
     * Открыть базу и **закоммитить** её открытие.
     *
     * ## Зачем отдельный метод, если есть `txn.openDatabase`
     *
     * `dbi` валиден только после коммита транзакции, в которой база была
     * открыта: если открыть её в транзакции и откатить, `dbi` умрёт. Держать
     * такой хрупкий инвариант в голове вызывающего — источник падений на
     * ровном месте, поэтому типовая форма «открой базу и дай мне её» живёт
     * здесь, а не в пользовательском коде.
     *
     * ## ⚠️ Не вызывать изнутри открытой пишущей транзакции
     *
     * Здесь берётся собственная пишущая транзакция. Если вызвать этот метод
     * из блока `write { txn -> ... }`, LMDB получит вторую пишущую транзакцию
     * на то же окружение и **заблокируется навсегда** — один писатель, ждёт
     * сам себя. Проверено на `lmdb-kdatabase`: тест висел на первом `put`.
     *
     * Внутри транзакции используйте `txn.openDatabase(...)` — он открывает
     * базу в текущей транзакции. Для этого у [LmdbTxn] есть [openDatabaseCached].
     *
     * Открытие кэшируется по имени: повторный вызов возвращает тот же объект
     * и не ходит в C.
     */
    fun database(
        name: String? = null,
        create: Boolean = true,
        duplicateKeys: Boolean = false,
        integerKeys: Boolean = false,
    ): LmdbDatabase = checkOpen {
        val key = name ?: ""
        openDatabases.getOrPut(key) {
            // Пишущая транзакция — потому что MDB_CREATE меняет метастраницу.
            // LMDB сериализует писателей сам, отдельная блокировка не нужна.
            val txn = begin(readOnly = false)
            try {
                val db = txn.openDatabase(
                    name = name,
                    create = create,
                    duplicateKeys = duplicateKeys,
                    integerKeys = integerKeys,
                )
                txn.commit()
                // Кэшируем ПОСЛЕ коммита: до него dbi ещё не валиден за
                // пределами транзакции.
                openDatabases[key] = db
                db
            } catch (e: Throwable) {
                runCatching { txn.abort() }
                throw e
            }
        }
    }

    /**
     * Имя базы, открытой в транзакции, — чтобы кэш знал о ней.
     *
     * Нужно, когда база открыта через `txn.openDatabase` внутри
     * пользовательской транзакции: после коммита объект остаётся валидным, и
     * следующий [database] с тем же именем обязан вернуть его, а не открывать
     * заново (это была бы лишняя пишущая транзакция).
     */
    fun rememberDatabase(name: String?, db: LmdbDatabase) {
        openDatabases.getOrPut(name ?: "") { db }
    }

    /**
     * Уже открытая база или `null`. Не создаёт базу и не ходит в C.
     *
     * Публичный, потому что нужен слоям адаптации в других модулях
     * (`lmdb-kdatabase`, `lmdb-korm`): `internal` в Kotlin Multiplatform не
     * виден за пределами модуля, а этим методом адаптер проверяет, не открыта
     * ли база, прежде чем брать пишущую транзакцию.
     */
    fun databaseOrNull(name: String?): LmdbDatabase? = openDatabases[name ?: ""]

    // ------------------------------------------------------- транзакции

    /**
     * Начать транзакцию вручную.
     *
     * Возвращает [LmdbTxn], который **обязан** быть завершён (`commit` или
     * `abort`). Для типовых случаев есть [read] и [write] — там это
     * гарантировано.
     */
    fun begin(readOnly: Boolean = false): LmdbTxn = checkOpen {
        val rc = IntArray(1)
        val parent = 0L
        val h = LmdbNative.txnBegin(
            handle, parent,
            if (readOnly) LmdbConstants.MDB_RDONLY else 0,
            rc,
        )
        if (h == 0L) throw fail(rc[0], "txn_begin")
        LmdbTxn(this, h, readOnly)
    }

    /**
     * Читающая транзакция с автоматическим завершением.
     *
     * Блок `block` получает [LmdbTxn] и работает с ним. После выхода транзакция
     * прерывается — для чтения это единственно верное завершение: коммитить
     * нечего, а `abort` освобождает слот читателя сразу.
     *
     * ## Почему блок не `suspend`
     *
     * Транзакция LMDB привязана к потоку, а `suspend`-функция имеет право
     * продолжиться на другом потоке — тогда транзакция «переедет» и сломается.
     * Поэтому API синхронный: вызывающий сам решает, в каком потоке работать
     * (`withContext(Dispatchers.IO)` на JVM — его выбор).
     */
    fun <T> read(block: (LmdbTxn) -> T): T = begin(readOnly = true).use { block(it) }

    /**
     * Пишущая транзакция с коммитом при успехе.
     *
     * Исключение в блоке — откат: незакоммиченная транзакция прерывается, и
     * изменений не остаётся. Это единственное поведение, которое не оставляет
     * БД в полусостоянии.
     */
    fun <T> write(block: (LmdbTxn) -> T): T = begin(readOnly = false).use { txn ->
        val result = block(txn)
        txn.commit()
        result
    }

    // ---------------------------------------------------------- служебное

    internal fun rawHandle(): Long = handle

    internal inline fun <T> checkOpen(block: () -> T): T {
        if (closed) throw IllegalStateException("окружение LMDB уже закрыто")
        return block()
    }

    internal fun fail(code: Int, op: String): LmdbException =
        LmdbException(code, "LMDB $op: ${LmdbNative.strError(code)}")

    /**
     * Закрыть окружение.
     *
     * Идемпотентно: повторный вызов ничего не делает. Открытые транзакции и
     * курсоры обязаны быть завершены до этого — LMDB не отслеживает их и
     * получит висячие указатели. `use { }` на транзакциях это обеспечивает.
     */
    override fun close() {
        if (closed) return
        closed = true
        LmdbNative.envClose(handle)
    }

    override fun toString(): String =
        "LmdbEnv(path=$path, open=$isOpen, mapSize=${config.mapSize})"

    companion object {
        /**
         * Открыть (или создать) окружение.
         *
         * Все параметры передаются напрямую: объект-конфигурация снаружи не
         * нужен, у каждого аргумента есть разумный дефолт. Каталог создаётся
         * вместе с родителями — предварительный `mkdir` не требуется.
         *
         * ```kotlin
         * // Минимум: путь и потолок размера.
         * LmdbEnv.open(path = "/var/lib/app/db", mapSize = 4L * 1024 * 1024 * 1024).use { env ->
         *     // ...
         * }
         *
         * // Только чтение, для контейнера с :ro.
         * LmdbEnv.open(path = "/data/db", readOnly = true).use { env -> /* ... */ }
         * ```
         *
         * ## Про mapSize
         *
         * Это **потолок** файла БД, а не текущий размер: LMDB резервирует
         * адресное пространство под будущий рост. Исчерпание даёт
         * `MDB_MAP_FULL` — не «диск кончился», а «потолок, который вы сами
         * назвали, достигнут». Дефолт — 1 ГБ, для больших объёмов задавать явно.
         *
         * ## Потоки и корутины
         *
         * `noTls = true` по умолчанию: слот читателя привязывается к
         * транзакции, а не к потоку. Без этого транзакция, «переехавшая» между
         * потоками диспетчера корутин, ломает окружение.
         *
         * При ошибке `mdb_env_open` окружение закрывается — иначе утёк бы
         * дескриптор файла. Это не гипотетика: `MDB_MAP_FULL` при
         * несовпадении размера карты с файлом и `MDB_INVALID` на чужом файле
         * случаются на ровном месте.
         */
        fun open(
            /** Каталог окружения. Создаётся вместе с родителями. */
            path: String,
            /** Потолок размера БД. LMDB резервирует адрес, а не диск. */
            mapSize: Long = 1L * 1024 * 1024 * 1024,
            /** Сколько именованных баз можно открыть. */
            maxDbs: Int = 16,
            /** Сколько читателей одновременно. Упирание даёт `MDB_READERS_FULL`. */
            maxReaders: Int = 126,
            /** Размер страницы. `0` — системный (обычно 4096). */
            pageSize: Int = 0,
            /** Права на файлы БД (только posix; на Windows игнорируется). */
            mode: Int = 0x1B6, // 0666
            /**
             * Открыть только на чтение.
             *
             * На read-only файловой системе LMDB не станет блокировать файл —
             * это единственный режим, который работает на CD-образе или в
             * контейнере с `:ro`.
             */
            readOnly: Boolean = false,
            /**
             * Не создавать подкаталог: `path` указывает прямо на файл данных.
             *
             * Нужно, когда БД — один файл (бэкапы, мобильные приложения).
             * Файл блокировки тогда будет `path` + `-lock`.
             */
            noSubdir: Boolean = false,
            /**
             * Писать через mmap вместо `write()`.
             *
             * Быстрее на больших объёмах, но ошибки в адресах попадут прямо в
             * файл БД — защиты от «дикой» записи не будет.
             */
            writeMap: Boolean = false,
            /**
             * Не сбрасывать на диск при коммите.
             *
             * Данные переживут падение процесса, но не падение машины. Годится
             * для кешей и тестов, не годится для того, что нельзя потерять.
             */
            noSync: Boolean = false,
            /**
             * Слоты читателей привязывать к транзакциям, а не к потокам.
             *
             * Обязательно, когда транзакции переезжают между потоками
             * (корутины на пуле диспетчеров — именно этот случай).
             */
            noTls: Boolean = true,
        ): LmdbEnv {
            val config = LmdbConfig(
                path = path,
                mapSize = mapSize,
                maxDbs = maxDbs,
                maxReaders = maxReaders,
                pageSize = pageSize,
                mode = mode,
                readOnly = readOnly,
                noSubdir = noSubdir,
                writeMap = writeMap,
                noSync = noSync,
                noTls = noTls,
            )
            val env = LmdbNative.envCreate()
            if (env == 0L) throw LmdbException(-1, "LMDB env_create: не хватает памяти")

            try {
                var rc = LmdbNative.envSetMapSize(env, config.mapSize)
                if (rc != LmdbResult.SUCCESS) throw LmdbException(rc, "LMDB env_set_mapsize")

                rc = LmdbNative.envSetMaxDbs(env, config.maxDbs)
                if (rc != LmdbResult.SUCCESS) throw LmdbException(rc, "LMDB env_set_maxdbs")

                rc = LmdbNative.envSetMaxReaders(env, config.maxReaders)
                if (rc != LmdbResult.SUCCESS) throw LmdbException(rc, "LMDB env_set_maxreaders")

                if (config.pageSize > 0) {
                    rc = LmdbNative.envSetPageSize(env, config.pageSize)
                    if (rc != LmdbResult.SUCCESS) throw LmdbException(rc, "LMDB env_set_pagesize")
                }

                val noSubdir = config.noSubdir
                if (!noSubdir) {
                    val mk = LmdbNative.mkdirs(config.path)
                    if (mk != LmdbResult.SUCCESS) {
                        throw LmdbException(mk, "LMDB mkdir ${config.path}")
                    }
                }

                rc = LmdbNative.envOpen(env, config.path, config.envFlags(), config.mode)
                if (rc != LmdbResult.SUCCESS) {
                    throw LmdbException(rc, "LMDB env_open ${config.path}")
                }
                return LmdbEnv(config, env)
            } catch (e: Throwable) {
                LmdbNative.envClose(env)
                throw e
            }
        }
    }
}
