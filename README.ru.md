> **Язык**: Русский | [English](./README.md)

# klmdb — LMDB для Kotlin Multiplatform

[LMDB](https://www.openldap.org/) (Lightning Memory-Mapped Database) для Kotlin
Multiplatform, собирается из исходников плагином `kn-clang`. Одна
C-реализация — два пути доставки: статическая линковка в native-бинарники через
cinterop и JNI-библиотека для JVM/Android.

LMDB 1.0.2 — актуальный формат на диске (файлы 0.9 **не** читаются, см.
[Переход с 0.9](#переход-с-09)).

## Подключение

Опубликовано в **Maven Central**, группа `pw.binom.db`.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    // Клиент: окружение, транзакции, именованные базы, курсоры.
    implementation("pw.binom.db:lmdb:0.1.0")

    // Опционально: хранение строк и индексы поверх LMDB (без SQL).
    implementation("pw.binom.db:lmdb-kdatabase:0.1.0")

    // Опционально: ORM поверх lmdb-kdatabase, метаданные из korm.
    implementation("pw.binom.db:lmdb-korm:0.1.0")
}
```

Таргетные артефакты (`-jvm`, `-android`, `-linuxx64`, `-linuxarm64`,
`-macosx64`, `-macosarm64`, `-iosarm64`, `-iossimulatorarm64`, `-mingwx64`,
`-androidnative*`, `-tvos*`, `-watchos*`) резолвятся из metadata-артефакта —
**вручную их не прописывать**.

Текущая версия — `0.1.0`; список лежит в реестре:

```bash
curl -s "https://repo1.maven.org/maven2/pw/binom/db/lmdb/maven-metadata.xml" | tail -12
```

### Что подтягивается, а что нет

`pw.binom.db:lmdb` не зависит **ни от чего** — ни корутин, ни сериализации.
Проект, которому нужно только key-value хранилище, получает ровно его.

Опциональные слои добавляют свои зависимости, а адаптеры тянут библиотеки
транзитивно:

| Ваша зависимость | Тянет за собой |
|---|---|
| `pw.binom.db:lmdb-kdatabase` | `pw.binom.db:kdatabase` (пул и контракты) |
| `pw.binom.db:lmdb-korm` | `pw.binom.db:korm` → `pw.binom.db:kdatabase` |

Все три лежат в Maven Central под одной группой, поэтому достаточно
`mavenCentral()`. Порядок релизов — `kdatabase` → `korm` → `klmdb`: если
зафиксировать версию `lmdb-korm`, чья `korm` ещё не в Central, резолв упадёт.

Если используете адаптеры, больше ничего не нужно — `LmdbTableStore` и
`LmdbOrm` работают напрямую, драйвер под ними не требуется:

```kotlin
implementation("pw.binom.db:lmdb-korm:0.1.0")
```

Этой одной строки хватает на весь стек: ядро LMDB, строковое хранилище с
индексами и ORM.

### Нативные библиотеки едут внутри артефактов

Ничего не нужно поставлять и настраивать. JVM-jar несёт
`/<konan_target>/libklmdb.so|.dylib|.dll` и распаковывает нужный при старте
(SHA-256 сверяется, каталог `~/.cache/klmdb/<версия>/`). Android-AAR несёт
`jni/<abi>/libklmdb.so` для всех четырёх ABI.

## Быстрый старт

```kotlin
import pw.binom.db.klmdb.LmdbEnv

// Все параметры передаются напрямую; дефолты покрывают обычный случай.
LmdbEnv.open(path = "/var/lib/myapp/db", mapSize = 4L * 1024 * 1024 * 1024).use { env ->
    val users = env.database("users")

    env.write { txn ->
        txn.put(users, "porfiry".encodeToByteArray(), "следователь".encodeToByteArray())
    }

    val value = env.read { txn -> txn.get(users, "porfiry".encodeToByteArray()) }
    println(value?.decodeToString()) // следователь
}
```

## Как устроен API

### Окружение

`LmdbEnv.open(path, mapSize, maxDbs, maxReaders, pageSize, mode, readOnly,
noSubdir, writeMap, noSync, noTls)` создаёт каталог (вместе с родителями) и
открывает окружение. У всех параметров кроме `path` есть дефолт, поэтому
именованные аргументы — обычная практика:

```kotlin
// Только чтение, остальное по умолчанию.
LmdbEnv.open(path = "/data/db", readOnly = true)

// Один файл вместо каталога, без fsync.
LmdbEnv.open(path = "/tmp/cache.db", noSubdir = true, noSync = true)
```

`mapSize` — это **потолок**, а не текущий размер: LMDB резервирует
адресное пространство, и исчерпание даёт `MDB_MAP_FULL`, а не «диск кончился».

`read { txn -> }` и `write { txn -> }` оборачивают транзакцию с гарантированным
завершением: исключение в `write` откатывает изменения.

### Один писатель, много читателей

LMDB допускает **одну** пишущую транзакцию на окружение и сколько угодно
читающих. Читатели не блокируются и не видят частичных записей — они держат
снимок на момент начала своей транзакции. Плата за долгое чтение: освобождённые
страницы не переиспользуются, пока снимок жив. Поэтому не держите читающую
транзакцию открытой дольше самого чтения.

Писатели сериализуются самим LMDB, а не этой библиотекой.

### Курсоры

`get` умеет только точное попадание по ключу. Всё остальное — обход по
порядку, диапазоны, дубли — через `LmdbCursor`:

```kotlin
env.read { txn ->
    txn.cursor(db).use { cur ->
        var entry = cur.seekRange("bravo".encodeToByteArray())
        while (entry != null && entry.key.decodeToString() <= "delta") {
            println(entry.key.decodeToString())
            entry = cur.next()
        }
    }
}
```

Ключи в LMDB всегда отсортированы (по байтам, либо численно при
`integerKeys = true`) — именно поэтому диапазонный поиск дешёв.

### Строки и индексы (`lmdb-kdatabase`)

`LmdbTableStore` отображает таблицу реляционного вида на ключ-значение:
первичный ключ — ключ LMDB, сериализованная строка — значение, каждый индекс —
своё дерево с составным ключом `uint32be(len(value)) || value || primaryKey`.
Префикс длины нужен, чтобы значения с `0x00` внутри не рвали границу диапазона.

`LmdbConnection` реализует `kdatabase.Connection` ради совместимости с пулом и
**громко отказывает** на `prepare(sql)` — LMDB не исполняет SQL, и притворяться
было бы хуже, чем отказать.

### ORM (`lmdb-korm`)

`LmdbOrm` читает метаданные сущности из `korm` (`@TableName`, `@Id`,
`@ColumnName`, `@Index`) и хранит строки через `lmdb-kdatabase`:

```kotlin
val orm = LmdbOrm.of(env)
orm.createSchema(User.serializer())
orm.insert(User.serializer(), User(id = "u1", name = "Порфирий", city = "Магнитогорск"))

val found = orm.findById(User.serializer(), "u1")
val sameCity = orm.findByIndex(User.serializer(), "city_idx", "Магнитогорск")
```

Целочисленные ключи кодируются big-endian фиксированной ширины: только тогда
побайтовый порядок совпадает с числовым (`9` раньше `10`, а не наоборот).

**Не поддержано осознанно:** `@AutoGenerated`-ключи (в LMDB нет
автоинкремента — генерируйте идентификатор сами), вложенные объекты и
коллекции (таблица плоская; выдаётся внятная ошибка, а не тихая потеря полей).

## Поддерживаемые таргеты

| Таргет | Нативная библиотека | Тесты гоняются |
|---|---|---|
| `jvm` | JNI `.so`/`.dylib`/`.dll` в jar | ✅ |
| `androidTarget` (AAR) | `jni/<abi>/libklmdb.so` ×4 | только сборка |
| `linuxX64` | cinterop | ✅ |
| `linuxArm64` | cinterop | только сборка |
| `macosX64` / `macosArm64` | cinterop | ✅ arm64 |
| `iosArm64` / `iosX64` / `iosSimulatorArm64` | cinterop | только сборка |
| `tvos*` / `watchos*` (кроме `watchosDeviceArm64`) | cinterop | только сборка |
| `mingwX64` | JNI `.dll` в jar | только сборка |
| `androidNativeArm32/Arm64/X86/X64` | cinterop | только сборка |

**JS/Wasm отсутствуют намеренно.** LMDB — это mmap и файловая система; в
браузере нет ни того, ни другого. Пустой klib, падающий на первом вызове, хуже
отсутствующего артефакта.

32-битные таргеты собираются с `-DMDB_VL32`: без него `pgno_t` — это `size_t`,
и карта упирается в 2 ГБ адресного пространства.

### Почему нет `watchosDeviceArm64`

`arm64_32` (Apple Watch) не объявлен — так же, как в `ksqlite`: kn-clang не
может скачать watchOS-сискрут для `arm64_32`, и сборка падает на `sys/types.h
not found`, хотя Xcode SDK этот заголовок содержит. Объявлять цель, которую
нельзя собрать, значит ломать `assemble` всем.

## Переход с 0.9

В LMDB 1.0 изменился формат на диске. Файлы 0.9 и 1.0 взаимно несовместимы.
Порядок миграции: экспорт `mdb_dump` версии 0.9, импорт `mdb_load` версии 1.0.
Эта библиотека несёт 1.0.2 и файлы 0.9 не откроет.

## Сборка

```bash
./gradlew :lmdb:jvmTest :lmdb:linuxX64Test     # тесты
./gradlew :lmdb:assemble                       # все артефакты, все таргеты
./gradlew :lmdb:buildJvmNative                 # JNI-библиотека под текущий хост
./gradlew :lmdb:verifyLmdbVersion :lmdb:verifyLmdbConstants # константы C против Kotlin
```

Требования: JDK 17+, `cc` для проверки констант, Android SDK
(`local.properties` → `sdk.dir`) для AAR. Дистрибутив Kotlin/Native ставится
автоматически.

Apple-артефакты собираются на macOS: Apple clang не умеет кросс-компилировать
в Linux/Windows с Darwin без правки SDK, а Apple-klib невоспроизводимы с
Linux-хоста.

### Релиз

Одна джоба GitHub Actions на `macos-latest` собирает все таргеты и публикует в
Maven Central одним Sonatype-деплойментом. Триггер — тег `N.N.N`; тег же
становится версией публикации.

**Порядок релизов не опционален.** Адаптеры зависят от upstream-артефактов,
поэтому релиз не по порядку падает на резолве:

```bash
# 1. контракты и пул (ни от чего не зависит)
cd kdatabase && git tag 0.1.0 && git push --tags

# 2. ORM (зависит от kdatabase)
cd korm && git tag 0.1.0 && git push --tags

# 3. этот репозиторий (адаптеры зависят от обоих)
cd LMDB && git tag 0.1.0 && git push --tags
```

Workflow `LMDB` перед сборкой проверяет Maven Central и падает с прописанным
порядком, если шаги 1–2 не выполнены. Maven Central неизменяем: опубликованную
версию нельзя заменить, только выпустить следующую. Перед тегом прогоняйте
`./gradlew publishToMavenLocal -Pversion=X.Y.Z -PskipSigning=true`.

Нужные секреты репозитория: `GPG_PRIVATE_KEY`, `GPG_PASSWORD`, `GPG_KEY_ID`,
`CENTRAL_USERNAME`, `CENTRAL_PASSWORD`. Подпись переключается на системный
`gpg` через `-PsigningUseGpg=true`, поэтому ключ должен быть импортирован в
keyring раннера — workflow делает это первыми шагами.

## Проверка корректности

Константы в `LmdbConstants.kt` **генерируются** из `third_party/lmdb/lmdb.h`
скриптом `third_party/lmdb/gen_constants.py` и сверяются с скомпилированной
C-программой через `verify_constants.py`. Сдвинутый код ошибки означает неверное
лечение в рантайме («ключ не найден» принят за «карта переполнена»), поэтому
числа берутся из заголовка, а не из памяти.

## Лицензия

Kotlin-исходники: Apache License 2.0 — см. [LICENSE](./LICENSE).

Исходники LMDB в `third_party/lmdb/` (`mdb.c`, `midl.c`, `midl.h`, `lmdb.h`) —
copyright Howard Chu, Symas Corp., лицензия **OpenLDAP Public License 2.8** —
см. `third_party/lmdb/LICENSE` и `third_party/lmdb/COPYRIGHT`. Это не Apache:
при распространении бинарников лицензия требует воспроизвести уведомление об
авторских правах и приложить текст лицензии — поэтому оба файла лежат и в
репозитории, и внутри артефактов.
