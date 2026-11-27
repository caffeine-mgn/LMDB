package pw.binom.db.klmdb

/**
 * Загрузка нативной библиотеки на десктопной JVM.
 *
 * Библиотека лежит внутри jar и распаковывается в `~/.cache/klmdb/<версия>/`
 * (см. [NativeLibraryLoader]). Так потребителю не нужно настраивать
 * `java.library.path` — достаточно положить артефакт в classpath.
 *
 * Android использует другой путь: там `.so` приходит из AAR и грузится
 * системным линкером, потому что распаковка из jar на современном Android
 * запрещена (linker namespace + SELinux).
 */
internal actual fun loadNativeLibrary() = NativeLibraryLoader.load()
