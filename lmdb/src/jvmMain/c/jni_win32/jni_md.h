/*
 * jni_md.h для Windows-цели, собранной НЕ на Windows.
 *
 * ## Зачем свой файл
 *
 * `jni_md.h` в JDK — платформенный. Linux-версия определяет
 * `JNIEXPORT` как `__attribute__((visibility("default")))`, а это ELF-атрибут:
 * на PE (Windows DLL) компилятор его молча игнорирует. Итог — DLL собирается,
 * но экспортирует только символы, помеченные `KLMDB_EXPORT` (`__declspec(dllexport)`),
 * а JNI-функции остаются внутренними. Потребитель на Windows получает
 * `UnsatisfiedLinkError` при первом же вызове.
 *
 * Проверено: `objdump -p libklmdb.dll` показывал 38 экспортов `klmdb_*` и ноль
 * `Java_*`, хотя объектный файл `klmdb_jni.c.o` содержал 37 `Java_*` символов.
 *
 * Поэтому для цели `mingw_x64` берётся этот файл: те же определения, что в
 * `jni_md.h` от Windows-JDK.
 *
 * ## Границы
 *
 * Здесь только макросы экспорта/импорта и `jlong`. Ничего платформенного
 * сверх этого `jni.h` не требует.
 */
#ifndef _JAVASOFT_JNI_MD_H_
#define _JAVASOFT_JNI_MD_H_

/*
 * На mingw `__declspec` поддерживается так же, как в MSVC: именно он
 * помещает символ в таблицу экспорта PE. `__cdecl` — соглашение вызова по
 * умолчанию для Win32 x64 (на x64 оно единственное).
 */
#define JNIEXPORT __declspec(dllexport)
#define JNIIMPORT __declspec(dllimport)
#define JNICALL __stdcall

typedef long jint;
typedef long long jlong;
typedef signed char jbyte;

#endif /* _JAVASOFT_JNI_MD_H_ */
