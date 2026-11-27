package pw.binom.db.klmdb

/**
 * Загрузка нативной библиотеки на Android.
 *
 * `System.loadLibrary("klmdb")` ищет `libklmdb.so` в каталогах приложения:
 * `jniLibs` AAR кладёт его в `lib/<abi>/`, откуда упаковщик APK переносит в
 * `nativeLibraryDir`. Распаковка из jar здесь не работает — Android
 * запрещает `dlopen` файлов из каталогов, доступных на запись (linker
 * namespace + SELinux).
 *
 * Имя без префикса `lib` и расширения: система сама добавит `lib` и `.so`.
 */
internal actual fun loadNativeLibrary() {
    System.loadLibrary("klmdb")
}
