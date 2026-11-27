import pw.binom.kotlin.clang.addStatic
import pw.binom.kotlin.clang.clangBuildDynamic
import pw.binom.kotlin.clang.clangBuildStatic
import pw.binom.kotlin.clang.compileTaskName
import pw.binom.kotlin.clang.eachNative
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.konan.target.Family
import org.jetbrains.kotlin.konan.target.HostManager
import org.jetbrains.kotlin.konan.target.KonanTarget

/*
 * klmdb — LMDB для Kotlin Multiplatform.
 *
 * Одна и та же C-реализация (LMDB 1.0.2 + шим) собирается двумя путями:
 *
 *  * native-таргеты — статический архив линкуется прямо в бинарник, cinterop
 *    генерирует Kotlin-объявления по lmdb_shim.h;
 *  * JVM/Android — динамическая библиотека с JNI-мостом, на десктопе
 *    упаковывается в jar, на Android — в jniLibs AAR.
 *
 * Логика работы с LMDB в обоих случаях — один и тот же lmdb_shim.c, поэтому
 * поведение платформ не может разойтись.
 */

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kn.clang)
    alias(libs.plugins.dokka)
    alias(libs.plugins.vanniktech.maven.publish)
}

group = "pw.binom.db"
version = (findProperty("version") as String?)
    ?.takeIf { it.isNotBlank() && it != "unspecified" }
    ?: System.getenv("GITHUB_REF_NAME")?.removePrefix("v")
    ?: "0.1.0"

val KOTLIN_VERSION = "2.4.21"

/**
 * Расширение kn-clang: единственный правильный источник путей к тулчейнам.
 *
 * Через него берётся NDK для Android-целей (`konanNdkDir`). Плагин знает про
 * хост, поэтому на Linux и на macOS путь будет верным без ветвлений у нас.
 */
val knClang: pw.binom.kotlin.clang.KnClangExtension =
    extensions.getByType(pw.binom.kotlin.clang.KnClangExtension::class.java)

// ------------------------------------------------------------------ C-исходники

/** Версия LMDB, вшитая в third_party. Проверяется задачей verifyLmdbVersion. */
val LMDB_VERSION = "1.0.2"

val THIRD_PARTY = rootProject.file("third_party/lmdb")
val LMDB_HDR = THIRD_PARTY
val JNI_SRC_DIR = file("${layout.projectDirectory}/src/jvmMain/c")

/**
 * Обязательные исходники LMDB.
 *
 * `crypto.c` и `cryptoc.c` из поставки 1.0 требуют libsodium и включаются
 * только при `MDB_USE_CRYPTO`; шифрование страниц мы не включаем по умолчанию —
 * это отдельное решение потребителя, а тянуть libsodium в библиотеку ради
 * неиспользуемой функции неправильно.
 */
val LMDB_SOURCES = listOf(
    THIRD_PARTY.resolve("mdb.c"),
    THIRD_PARTY.resolve("midl.c"),
    THIRD_PARTY.resolve("lmdb_shim.c"),
)

/**
 * 32-битные таргеты.
 *
 * Перечислены явно, потому что у `KonanTarget` нет публичного свойства
 * «разрядность»: `Architecture` в KGP не даёт `bitness`, а `target.name`
 * даёт строку вида `android_arm32`. Список конечен и меняется раз в год,
 * поэтому явное перечисление честнее рефлексии по имени.
 *
 * Зачем вообще знать разрядность: на 32 битах `pgno_t` = `size_t`, и LMDB
 * упирается в 2 ГБ адресного пространства. `-DMDB_VL32` переключает номер
 * страницы на 64-битный и снимает ограничение; без него сборка проходит, но
 * большая БД падает на `MDB_MAP_FULL` задолго до заявленного mapSize.
 */
val THIRTY_TWO_BIT_TARGETS = setOf(
    KonanTarget.ANDROID_ARM32,
    KonanTarget.ANDROID_X86,
    KonanTarget.WATCHOS_ARM32,
)

fun cFlagsFor(target: KonanTarget): List<String> = buildList {
    add("-std=gnu99")
    add("-O2")
    if (target in THIRTY_TWO_BIT_TARGETS) {
        add("-DMDB_VL32")
    }
    // LMDB использует pthread_mutex с robust-атрибутом; на glibc и bionic он
    // объявлен только при _GNU_SOURCE.
    add("-D_GNU_SOURCE")
}

// ------------------------------------------------------------------- jniLibs

/**
 * Дерево `jniLibs` для AAR: `<abi>/libklmdb.so`.
 *
 * AGP копирует всё из этого каталога в `jni/<abi>/` архива, а упаковщик APK
 * переносит в `lib/<abi>/` — единственное место, откуда Android-линкер
 * способен загрузить библиотеку.
 */
val ANDROID_JNI_LIBS_DIR = layout.buildDirectory.dir("androidJniLibs")
val androidNativeCopyTasks = mutableListOf<TaskProvider<*>>()

/** ABI-имена, которые понимает AGP. Порядок не важен, важно совпадение имён. */
val androidAbiByTarget = linkedMapOf(
    KonanTarget.ANDROID_ARM64 to "arm64-v8a",
    KonanTarget.ANDROID_X64 to "x86_64",
    KonanTarget.ANDROID_ARM32 to "armeabi-v7a",
    KonanTarget.ANDROID_X86 to "x86",
)

/**
 * Проверка, что NDK для Android-таргета реально доступен.
 *
 * Спрашиваем у самого плагина (`KnClangExtension.toolchain`), а не ищем по
 * `~/.konan/dependencies` вручную. Это принципиально: имя каталога зависит от
 * ХОСТА (`target-toolchain-2-linux-android_ndk` на Linux, `-osx-` на macOS), и
 * самодельный поиск по linux-образцу на маке давал «тулчейна нет» — задачи
 * сборки `.so` пропускались, AAR собирался без единой ABI.
 *
 * Проверяем `sysRoot`, а НЕ `toolchain`: у Android-целей `toolchain == null`
 * (это не отдельный NDK-каталог, сискрут плагин отдаёт отдельным полем).
 * Проверено живым прогоном на маке:
 *   toolchain=null
 *   sysRoot=~/.konan/dependencies/target-sysroot-1-android_ndk/android-21/arch-arm64
 *
 * Возвращает true, если плагин смог разрешить сискрут и тот существует.
 */
fun isNdkAvailable(target: KonanTarget): Boolean = runCatching {
    val sysRoot = knClang.toolchain(target).sysRoot
    sysRoot.exists()
}.getOrDefault(false)

/*
 * Статические архивы по таргетам. Заполняется внутри `kotlin { }` (там есть
 * `eachNative`), но объявлена до него: JNI-сборка под Android зависит от
 * статической сборки того же таргета — она распаковывает NDK-сискрут.
 */
val nativeStaticTasks = mutableMapOf<KonanTarget, Task>()

/**
 * Задача KGP, которая ставит дистрибутив Kotlin/Native.
 *
 * Берётся через `matching`, а не `named`: KGP регистрирует её лениво, и на
 * этапе конфигурации `:lmdb` её может ещё не быть — `named` падает с
 * «Task not found». Пустой `matching` безвреден: если задачи нет, зависимость
 * просто не создаётся.
 *
 * Зачем зависимость вообще: kn-clang умеет ставить K/N сам, но KGP делает это
 * параллельно, и при `org.gradle.parallel=true` два установщика гоняются за
 * один каталог `~/.konan`. Явный порядок убирает гонку.
 */
val konanDownload = tasks.matching { it.name == "downloadKotlinNativeDistribution" }

/**
 * Задачи копирования десктопных .so в дерево ресурсов jar.
 *
 * Объявлены до `kotlin { }` по той же причине, что и [nativeStaticTasks]:
 * `jvmProcessResources` настраивается в конце файла и локальные `val` из
 * блока `kotlin { }` там не видны.
 */
val jvmCopyTasks = mutableMapOf<KonanTarget, TaskProvider<Copy>>()

// ------------------------------- цели JVM-библиотеки (объявлены до kotlin { })

val currentHost = HostManager.host
val isMacHost = currentHost == KonanTarget.MACOS_X64 ||
    currentHost == KonanTarget.MACOS_ARM64

val jvmHostTargets = buildList {
    /*
     * Полный набор целей на ЛЮБОМ хосте — включая мак.
     *
     * Почему не «на маке только макось»: jar несёт нативные библиотеки внутри,
     * и jar, собранный на маке с одной macos_arm64, сломан для потребителя на
     * Linux/Windows — он получит «нет нативной библиотеки в jar». А
     * публикуется ОДНА версия, и её скачивают все.
     *
     * Кросс-компиляция идёт LLVM из дистрибутива Kotlin/Native (не Apple
     * clang), сискруты kn-clang скачивает сам. Apple-артефакты при этом
     * собираются только на маке — иного пути к Xcode SDK нет.
     */
    add(KonanTarget.LINUX_X64)
    add(KonanTarget.LINUX_ARM64)
    add(KonanTarget.MINGW_X64)
    add(KonanTarget.MACOS_X64)
    add(KonanTarget.MACOS_ARM64)
    // Android-ABI: NDK-сискрут распаковывает kn-clang, от хоста не зависит.
    addAll(androidAbiByTarget.keys)
}

val jdkHome = System.getenv("JAVA_HOME")
val jdkInclude = listOfNotNull(
    jdkHome?.let { "$it/include" },
    "/usr/lib/jvm/java-21-openjdk/include",
    "/usr/lib/jvm/java-17-openjdk/include",
    "/usr/lib/jvm/default-java/include",
).firstOrNull { File(it).exists() } ?: ""

val hostJdkPlatform = when (HostManager.host.family) {
    Family.MINGW -> "win32"
    Family.OSX, Family.IOS, Family.TVOS, Family.WATCHOS -> "darwin"
    else -> "linux"
}

val jvmBuildTasks = jvmHostTargets.associateWith { target ->
    val isAndroid = target.family == Family.ANDROID
    val platformDir = when (target.family) {
        Family.LINUX, Family.ANDROID -> "linux"
        Family.OSX -> "darwin"
        Family.MINGW -> "win32"
        else -> "linux"
    }
    /*
     * Платформенный `jni_md.h` (`win32/` vs `linux/`) важен только на
     * Windows; Linux-JDK не содержит `include/win32`, и попытка взять
     * именно его молча пропускала mingw-сборку. Поэтому — фолбэк на
     * платформу хоста.
     */
    val jdkIncludePlatform = listOfNotNull(
        jdkHome?.let { "$it/include/$platformDir" },
        "/usr/lib/jvm/java-21-openjdk/include/$platformDir",
    ).firstOrNull { File(it).exists() }
        ?: jdkHome?.let { "$it/include/$hostJdkPlatform" }?.takeIf { File(it).exists() }
        ?: jdkInclude

    clangBuildDynamic(target = target, name = "klmdb") {
        konanVersion.set(KOTLIN_VERSION)
        compileArgs(*cFlagsFor(target).toTypedArray())
        // Android-линкер резолвит все символы при dlopen, поэтому libm
        // нужен явно (LMDB тянет log/pow из math.h).
        if (isAndroid) linkArgs("-lm")
        include(LMDB_HDR)
        include(JNI_SRC_DIR)
        if (!isAndroid) {
            if (jdkInclude.isNotEmpty()) include(File(jdkInclude))
            /*
             * `jni_md.h` — платформенный файл JDK, и порядок include решает.
             *
             * Две ловушки, обе проверены живой сборкой:
             *
             * 1. mingw-цель: Linux-JDK определяет JNIEXPORT через
             *    ELF-visibility, PE её игнорирует — DLL собирается, но
             *    экспортирует ноль `Java_*` (objdump: 38 `klmdb_*`, 0 `Java_*`).
             * 2. Linux-цель на маке: в macOS-JDK лежит только darwin-версия,
             *    и задача kn-clang молча пропускается по `onlyIf` — jar уезжает
             *    в Central без `libklmdb.so`.
             *
             * Поэтому подкладываем свою версию заголовка ПЕРВОЙ для своей
             * платформы. Файлы — копии из OpenJDK 21 (см. комментарии в них),
             * зафиксированы в репозитории: сборка не зависит от доступности
             * raw.githubusercontent.com.
             */
            val provisionedJni = when (target.family) {
                Family.MINGW -> project.file("src/jvmMain/c/jni_win32")
                Family.LINUX -> project.file("src/jvmMain/c/jni_linux")
                else -> null
            }
            if (provisionedJni != null && provisionedJni.exists()) {
                include(provisionedJni)
            }
            if (jdkIncludePlatform.isNotEmpty()) include(File(jdkIncludePlatform))
        }
        LMDB_SOURCES.forEach { compileFile(it) }
        compileFile(JNI_SRC_DIR.resolve("klmdb_jni.c"))
        optimizationLevel(2)
    }.also { task ->
        task.dependsOn(konanDownload)
        if (isAndroid) {
            /*
             * NDK-сискрут распаковывается статической сборкой того же
             * таргета; без этой зависимости onlyIf оценится слишком рано.
             *
             * Зависимость ленивая: `nativeStaticTasks` заполняется внутри
             * блока `kotlin { }`, а `jvmBuildTasks` вычисляется ДО него
             * (объявлен выше по файлу). Прямой `getValue` здесь падает с
             * «Key is missing in the map» на этапе конфигурации.
             */
            task.dependsOn(provider { nativeStaticTasks.getValue(target) })
        }
        if (target != currentHost) {
            task.onlyIf("${target.name}: тулчейн доступен") {
                if (isAndroid) {
                    // У Android-целей toolchain == null, признак готовности —
                    // существующий sysRoot, разрешённый самим плагином.
                    isNdkAvailable(target)
                } else {
                    // Кросс-сборка под чужой десктоп требует JDK-заголовков.
                    jdkInclude.isNotEmpty()
                }
            }
        }
    }
}


// ---------------------------------------------------------------------- Kotlin

kotlin {
    /*
     * Группа `jvmShared`: код, общий у десктопной JVM и Android. Обе платформы
     * ходят в C через один и тот же JNI-мост, отличается только способ
     * загрузки библиотеки. Без этой группы пришлось бы дублировать 40
     * external-объявлений.
     */
    applyDefaultHierarchyTemplate {
        common {
            group("jvmShared") {
                withJvm()
                withAndroidTarget()
            }
        }
    }

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        /*
         * Оба варианта обязательны: runtime-классpath Android-приложения несёт
         * BuildTypeAttr=debug, и без published debug-варианта Gradle молча
         * подставит klibdb-jvm (jar без jniLibs) — он на Android не загрузится.
         */
        publishLibraryVariants("release", "debug")
    }

    // ---- Native: posix-семейство
    linuxX64()
    linuxArm64()
    mingwX64()
    macosX64()
    macosArm64()

    // ---- Apple mobile
    iosX64()
    iosArm64()
    iosSimulatorArm64()
    tvosX64()
    tvosArm64()
    tvosSimulatorArm64()
    watchosX64()
    watchosArm32()
    watchosArm64()
    watchosSimulatorArm64()

    // ---- Android Native (Kotlin/Native klib для bionic)
    androidNativeArm32()
    androidNativeArm64()
    androidNativeX86()
    androidNativeX64()

    /*
     * JS/Wasm не объявляются намеренно: LMDB — это mmap и файловая система,
     * которых в браузере нет. Пустой klib, который падает на первом вызове,
     * хуже отсутствующего артефакта: потребитель узнаёт о проблеме на сборке,
     * а не в проде.
     */

    // ------------------------------------------------ native: статика + cinterop

    /*
     * Для каждого native-таргета: собрать mdb.c + midl.c + lmdb_shim.c в один
     * статический архив и прилинковать его к бинарнику. cinterop читает
     * только lmdb_shim.h — lmdb.h в Kotlin не протекает.
     */
    eachNative {
        val staticTask = clangBuildStatic(target = konanTarget, name = "lmdb") {
            konanVersion.set(KOTLIN_VERSION)
            compileArgs(*cFlagsFor(konanTarget).toTypedArray())
            include(LMDB_HDR)
            LMDB_SOURCES.forEach { compileFile(it) }
            optimizationLevel(2)
        }
        // kn-clang умеет ставить Kotlin/Native сам, но KGP делает это
        // параллельно; без явной зависимости два установщика гоняются за один
        // каталог ~/.konan при org.gradle.parallel=true.
        staticTask.dependsOn(konanDownload)
        nativeStaticTasks[konanTarget] = staticTask

        tasks.findByName(compileTaskName)?.dependsOn(staticTask)

        binaries {
            compilations["main"].apply {
                addStatic(staticTask.staticFile)
                cinterops {
                    create("lmdbShim") {
                        defFile = project.file("src/nativeInterop/cinterop/lmdb_shim.def")
                        packageName = "pw.binom.db.klmdb.internal"
                        includeDirs(LMDB_HDR.absolutePath)
                    }
                }
            }
        }
    }

    // ------------------------------------------- JVM/Android: динамика через JNI

    /*
     * Какие хосты для JVM-библиотеки собираем.
     *
     * Linux-хост кросс-компилирует linux_x64, linux_arm64, mingw_x64 и все
     * четыре Android-ABI. Apple-артефакты собираются на маке: Apple clang не
     * умеет в Linux/Windows без SDK-хакерства. Это правило пользователя —
     * «Apple собираем на маке, сомнительные полимеры не нужны».
     *
     * `jvmHostTargets` и `jvmBuildTasks` объявлены на уровне скрипта (выше
     * блока `kotlin { }`), а не здесь: задача `buildJvmNative` объявляется
     * ниже блока и локальные `val` из него уже не видит.
     */
    /*
     * Десктопные .so/.dylib/.dll пакуются в jar как /<target>/libklmdb.<ext>.
     * Android-сборки в jar не попадают: .so из jar на Android не загрузить,
     * они идут в jniLibs AAR.
     */
    jvmBuildTasks
        .filterKeys { it.family != Family.ANDROID }
        .forEach { (target, buildTask) ->
            val ext = when (target.family) {
                Family.MINGW -> "dll"
                Family.OSX, Family.IOS, Family.TVOS, Family.WATCHOS -> "dylib"
                else -> "so"
            }
            val outDir = layout.buildDirectory
                .dir("processed-resources/native/${target.name}")
                .get().asFile
            jvmCopyTasks[target] = tasks.register(
                "copyKlmdbNativeLib${target.name}",
                Copy::class.java,
            ) {
                from(buildTask.dynamicFile)
                rename { "libklmdb.$ext" }
                into(outDir)
            }
        }

    androidNativeCopyTasks += androidAbiByTarget.map { (target, abi) ->
        val buildTask = jvmBuildTasks.getValue(target)
        tasks.register("copyAndroidKlmdb${target.name}", Copy::class.java) {
            from(buildTask.dynamicFile)
            rename { "libklmdb.so" }
            into(ANDROID_JNI_LIBS_DIR.get().dir(abi))
        }
    }

    sourceSets {
        commonMain.dependencies {
            // Публичный API не тянет ничего: LMDB работает через expect/actual,
            // а модели — обычные data-классы. Это осознанно: у потребителя не
            // должно быть транзитивных зависимостей из-за KV-хранилища.
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        /*
         * Тестовые утилиты (временный каталог) реализованы для POSIX-таргетов
         * одним файлом: набор `platform.posix` у linux/macos/apple/androidNative
         * одинаков. Отдельный source set, а не `linuxX64Test`, потому что тесты
         * объявлены в `commonTest` и компилятор требует `actual` для каждого
         * таргета, где они собираются.
         *
         * `mingwX64` из набора исключён: POSIX API там нет. На нём собирается
         * только основная библиотека, тесты не запускаются.
         */
        /*
         * `posixTest` шаблон иерархии НЕ создаёт (он даёт только `posixMain`),
         * поэтому заводим сами и вешаем на `commonTest`.
         *
         * Зачем вообще: тесты объявлены в `commonTest`, и компилятор требует
         * `actual` для каждого таргета, где они собираются. Один POSIX-файл
         * покрывает linux/macos/apple/androidNative — набор `platform.posix`
         * у них одинаков. `mingwX64` в набор не входит: POSIX API там нет,
         * на нём собирается только библиотека.
         */
        val posixTest by creating {
            dependsOn(commonTest.get())
        }
        getByName("linuxX64Test").dependsOn(posixTest)
        getByName("linuxArm64Test").dependsOn(posixTest)
        getByName("macosX64Test").dependsOn(posixTest)
        getByName("macosArm64Test").dependsOn(posixTest)
        getByName("iosX64Test").dependsOn(posixTest)
        getByName("iosArm64Test").dependsOn(posixTest)
        getByName("iosSimulatorArm64Test").dependsOn(posixTest)
        getByName("tvosX64Test").dependsOn(posixTest)
        getByName("tvosArm64Test").dependsOn(posixTest)
        getByName("tvosSimulatorArm64Test").dependsOn(posixTest)
        getByName("watchosX64Test").dependsOn(posixTest)
        getByName("watchosArm32Test").dependsOn(posixTest)
        getByName("watchosArm64Test").dependsOn(posixTest)
        getByName("watchosSimulatorArm64Test").dependsOn(posixTest)
        getByName("androidNativeArm32Test").dependsOn(posixTest)
        getByName("androidNativeArm64Test").dependsOn(posixTest)
        getByName("androidNativeX86Test").dependsOn(posixTest)
        getByName("androidNativeX64Test").dependsOn(posixTest)
        val jvmTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }

        // Собранные .so кладутся в jar вместе с классами.
        tasks.named("jvmProcessResources", Copy::class.java).configure {
            dependsOn(jvmCopyTasks.values)
            from(layout.buildDirectory.dir("processed-resources/native"))
            include("**/*.so", "**/*.dylib", "**/*.dll")
        }
    }
}

// ------------------------------------------------------------------- Android

android {
    namespace = "pw.binom.db.klmdb"
    compileSdk = 35

    defaultConfig {
        // LMDB требует mmap; на API 21+ он работает штатно, но
        // posix_memalign и robust-mutex стабильны с 23.
        minSdk = 23
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].jniLibs.srcDir(ANDROID_JNI_LIBS_DIR)
}

afterEvaluate {
    tasks.named("preBuild") {
        dependsOn(androidNativeCopyTasks)
    }
}

// ------------------------------------------------------------------- проверки

/**
 * Версия LMDB в исходниках должна совпадать с объявленной.
 *
 * Проверка ловит ситуацию «обновили third_party, забыли версию в тексте»:
 * README и POM начнут врать о том, что внутри.
 */
val verifyLmdbVersion by tasks.registering {
    group = "verification"
    description = "Сверить версию LMDB в lmdb.h с объявленной в build.gradle.kts"
    val header = THIRD_PARTY.resolve("lmdb.h")
    val expected = LMDB_VERSION
    doLast {
        val text = header.readText()
        fun minor(name: String) = Regex("#define\\s+$name\\s+(\\d+)")
            .find(text)?.groupValues?.get(1)
        val actual = listOf("MDB_VERSION_MAJOR", "MDB_VERSION_MINOR", "MDB_VERSION_PATCH")
            .map { minor(it) ?: error("в lmdb.h нет $it") }
            .joinToString(".")
        if (actual != expected) {
            error(
                "Версия LMDB в исходниках ($actual) не совпадает с объявленной " +
                    "в build.gradle.kts ($expected). Обновите LMDB_VERSION или исходники.",
            )
        }
        logger.lifecycle("LMDB $actual — версия совпадает")
    }
}

/**
 * Константы Kotlin должны совпадать с lmdb.h.
 *
 * Скрипт компилирует C-программу, печатающую значения, и сверяет с
 * `LmdbConstants.kt`. Расхождение — падение: перепутанный код возврата
 * означает неверное лечение ошибки в рантайме.
 */
val verifyLmdbConstants by tasks.registering(Exec::class) {
    group = "verification"
    description = "Сверить LmdbConstants.kt с живым C (нужен cc)"
    workingDir = layout.projectDirectory.asFile.parentFile
    commandLine("python3", "third_party/lmdb/verify_constants.py")
}

/**
 * Собрать JVM-библиотеку под текущий хост — быстрый способ проверить, что C
 * компилируется и JNI-мост линкуется, не дожидаясь всех таргетов.
 */
val buildJvmNative by tasks.registering {
    group = "build"
    description = "Собрать динамическую библиотеку под текущий хост"
    dependsOn(jvmHostTargets.mapNotNull { jvmBuildTasks[it] })
}

tasks.named("check") {
    dependsOn(verifyLmdbVersion, verifyLmdbConstants)
}

// ------------------------------------------------------------------ публикация

tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = true
        events("started", "passed", "failed", "skipped")
    }
}

tasks.named<Jar>("jvmJar") {
    manifest {
        attributes["Implementation-Title"] = "klmdb"
        // NativeLibraryLoader берёт отсюда каталог кэша.
        attributes["Implementation-Version"] = project.version.toString()
    }
}

mavenPublishing {
    /*
     * Maven Central через vanniktech 0.37. В CI (тег) публикуем и подписываем;
     * локально `-PskipSigning=true` позволяет прогнать publishToMavenLocal без
     * GPG-ключа — иначе сборка требует приватный ключ даже для проверки POM.
     */
    publishToMavenCentral(automaticRelease = true)

    /*
     * Два режима подписи, как в ksqlite:
     *
     *  * CI (тег): `-PsigningUseGpg=true` — ключ уже импортирован в системный
     *    keyring джобой «Import GPG key», Gradle зовёт бинарь `gpg` через
     *    `useGpgCmd()`, имя ключа и парольная фраза приходят свойствами.
     *  * локально: `-PskipSigning=true` — publishToMavenLocal без ключа, иначе
     *    сборка требует приватный ключ даже для проверки POM.
     */
    if (findProperty("skipSigning") != "true") signAllPublications()

    /*
     * artifactId = `lmdb`, а не `klmdb`: модуль Gradle называется `:lmdb`, и
     * ровно так его объявляют зависимые модули и README. Расхождение имени
     * проекта и координаты даёт артефакт, который никто не сможет подключить:
     * опубликовалось бы `pw.binom.db:klmdb`, а ждут `pw.binom.db:lmdb`.
     */
    coordinates(group.toString(), "lmdb", version.toString())

    pom {
        name.set("lmdb")
        description.set("LMDB for Kotlin Multiplatform")
        url.set("https://github.com/caffeine-mgn/LMDB")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("subochev")
                name.set("Anton Subochev")
                email.set("caffeine.mgn@gmail.com")
            }
        }
        scm {
            connection.set("https://github.com/caffeine-mgn/LMDB.git")
            url.set("https://github.com/caffeine-mgn/LMDB")
        }
    }
}

/*
 * Переключение подписи на системный gpg.
 *
 * vanniktech берёт ключ из signing-расширения, а не сам. В CI ключ импортирован
 * в keyring, поэтому useGpgCmd() заставляет Gradle звать бинарь gpg вместо
 * чтения ключа из свойств — так же, как в ksqlite, kdns и kn-clang.
 */
pluginManager.withPlugin("signing") {
    if (findProperty("signingUseGpg") == "true") {
        extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") {
            useGpgCmd()
        }
        logger.lifecycle("[signing] системный gpg (ключ из keyring)")
    }
}
