package pw.binom.db.klmdb

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Загрузчик нативной библиотеки для десктопной JVM.
 *
 * ## Что делает
 *
 * Достаёт из jar `/<konan_target>/libklmdb.<ext>` и грузит через
 * `System.load()`. Раскладку создаёт Gradle (`copyKlmdbNativeLib*`), путь
 * внутри jar — имя Konan-таргета (`linux_x64`, `mingw_x64`, ...).
 *
 * ## Почему не `System.loadLibrary`
 *
 * `loadLibrary` требует, чтобы потребитель выставил `-Djava.library.path`.
 * Библиотека, которую нельзя просто положить в classpath, — это библиотека,
 * которую не будут использовать.
 *
 * ## Почему SHA-256 и каталог на пользователя
 *
 * Библиотека распаковывается в `~/.cache/klmdb/<версия>/`, то есть в путь,
 * который знает любой процесс этого пользователя. Классическая атака —
 * подменить файл до старта чужой JVM. Поэтому хэш считается по потоку из
 * jar (jar подписан и защищён от подмены) и сверяется с файлом на диске;
 * несовпадение — файл перезаписывается. Права на каталог —
 * `700`, на файл — `700/exe`.
 *
 * Android этим путём не ходит: там `.so` лежит в `jniLibs` AAR и грузится
 * системным линкером по имени (см. `androidMain` actual).
 */
internal object NativeLibraryLoader {

    /**
     * Версия для каталога кэша.
     *
     * Берётся из манифеста jar (`Implementation-Version`, проставляется
     * Gradle). При запуске из `build/classes` (тесты, IDE) манифеста нет —
     * тогда `dev`, чтобы тесты не делили каталог с релизом.
     */
    private val VERSION: String =
        NativeLibraryLoader::class.java.`package`?.implementationVersion ?: "dev"

    private val loaded = ConcurrentHashMap.newKeySet<String>()
    private val locks = ConcurrentHashMap<String, ReentrantLock>()

    fun load() {
        val target = currentTarget()
        val fileName = currentLibFileName()
        val cached = cachePath(fileName)
        val lock = locks.computeIfAbsent(fileName) { ReentrantLock() }
        lock.withLock {
            extractIfNeeded(target, fileName, cached)
            if (loaded.add(fileName)) {
                System.load(cached.toAbsolutePath().toString())
            }
        }
    }

    private fun extractIfNeeded(target: String, fileName: String, cached: Path) {
        val expected = inJarSha256(target, fileName)
        if (Files.exists(cached) && expected.contentEquals(sha256OfFile(cached)) &&
            isSecurelyOwned(cached)
        ) {
            return
        }
        Files.createDirectories(cached.parent, *ownerOnlyDirAttrs())
        val temp = Files.createTempFile(cached.parent, "klmdb-", ".tmp")
        try {
            writeFromJar(target, fileName, temp)
            validateHash(expected, temp)
            tightenPermissions(temp)
            Files.move(
                temp, cached,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun validateHash(expected: ByteArray, file: Path) {
        if (!expected.contentEquals(sha256OfFile(file))) {
            error(
                "klmdb: контрольная сумма нативной библиотеки не совпала после распаковки. " +
                    "Возможна подмена файла в каталоге кэша.",
            )
        }
    }

    private fun inJarSha256(target: String, fileName: String): ByteArray =
        resourceStream(target, fileName).use { sha256OfStream(it) }

    private fun writeFromJar(target: String, fileName: String, dest: Path) {
        resourceStream(target, fileName).use { input ->
            Files.newOutputStream(dest).use { input.copyTo(it) }
        }
    }

    private fun resourceStream(target: String, fileName: String): InputStream {
        val path = "/$target/$fileName"
        return NativeLibraryLoader::class.java.getResourceAsStream(path)
            ?: error(
                "klmdb: в jar нет нативной библиотеки по пути $path. " +
                    "Десктопная JVM поддерживает linux_x64, linux_arm64, macos_x64, " +
                    "macos_arm64, mingw_x64. На Android используется AAR: там .so " +
                    "лежит в jniLibs и грузится системным линкером.",
            )
    }

    private fun sha256OfFile(path: Path): ByteArray =
        Files.newInputStream(path).use { sha256OfStream(it) }

    private fun sha256OfStream(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var n = input.read(buf)
        while (n >= 0) {
            if (n > 0) digest.update(buf, 0, n)
            n = input.read(buf)
        }
        return digest.digest()
    }

    private fun tightenPermissions(file: Path) {
        try {
            val f = file.toFile()
            f.setReadable(true, true)
            f.setWritable(true, true)
            f.setExecutable(true, true)
        } catch (_: SecurityException) {
            // Песочница запрещает менять права: файл всё равно наш.
        }
        try {
            Files.setPosixFilePermissions(
                file,
                EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            )
        } catch (_: UnsupportedOperationException) {
            // Не POSIX (Windows): права не применимы.
        }
    }

    private fun isSecurelyOwned(file: Path): Boolean = try {
        val allowed = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
        )
        Files.getPosixFilePermissions(file).all { it in allowed }
    } catch (_: UnsupportedOperationException) {
        true
    } catch (_: java.io.IOException) {
        false
    }

    private fun ownerOnlyDirAttrs(): Array<FileAttribute<*>> = try {
        arrayOf(
            PosixFilePermissions.asFileAttribute(
                EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            ),
        )
    } catch (_: UnsupportedOperationException) {
        emptyArray()
    }

    /** Имя Konan-таргета по текущей OS/arch — так называется каталог в jar. */
    private fun currentTarget(): String {
        val os = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        return when {
            os.contains("linux") && (arch.contains("amd64") || arch == "x86_64") -> "linux_x64"
            os.contains("linux") && (arch.contains("aarch64") || arch.contains("arm64")) ->
                "linux_arm64"

            os.contains("mac") && (arch.contains("amd64") || arch == "x86_64") -> "macos_x64"
            os.contains("mac") && (arch.contains("aarch64") || arch.contains("arm64")) ->
                "macos_arm64"

            os.contains("windows") && (arch.contains("amd64") || arch == "x86_64") -> "mingw_x64"
            else -> error("klmdb: платформа не поддерживается: $os / $arch")
        }
    }

    private fun currentLibFileName(): String {
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.contains("windows") -> "libklmdb.dll"
            os.contains("mac") -> "libklmdb.dylib"
            else -> "libklmdb.so"
        }
    }

    private fun cachePath(fileName: String): Path {
        val home = System.getProperty("user.home") ?: System.getProperty("java.io.tmpdir")
        val os = System.getProperty("os.name").lowercase()
        val root = if (os.contains("windows")) {
            Path.of(home, "klmdb")
        } else {
            Path.of(home, ".cache", "klmdb")
        }
        return root.resolve(VERSION).resolve(fileName)
    }

    /** Диагностика: где ищется библиотека. Полезно при `UnsatisfiedLinkError`. */
    fun describe(): String {
        val file = File(cachePath(currentLibFileName()).toUri())
        return "target=${currentTarget()} file=${currentLibFileName()} cache=${file.parent}"
    }
}
