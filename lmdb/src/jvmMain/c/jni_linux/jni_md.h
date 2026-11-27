/*
 * jni_md.h для Linux-цели, собранной НЕ на Linux.
 *
 * ## Зачем свой файл
 *
 * `jni_md.h` в JDK — платформенный: в macOS-JDK лежит только darwin-версия, в
 * Linux-JDK — только linux. При кросс-сборке JVM-библиотеки с мака под
 * `linux_x64`/`linux_arm64` нужного заголовка нет, и задача kn-clang **молча
 * пропускается** (`onlyIf` по наличию заголовков) — jar уезжает в Central без
 * `libklmdb.so`, а потребитель на Linux падает на `UnsatisfiedLinkError` при
 * первом вызове.
 *
 * Этот файл — копия `src/java.base/unix/native/include/jni_md.h` из OpenJDK 21
 * (GPLv2 + Classpath Exception; используется только как заголовок для
 * компиляции, не линкуется и не распространяется отдельно).
 *
 * ## Почему не качать из сети в CI
 *
 * Качать можно и так делает serial-kmp, но локальный файл надёжнее: сборка не
 * зависит от доступности raw.githubusercontent.com, а содержимое зафиксировано
 * в репозитории и видно в диффе.
 *
 * ## Границы
 *
 * Здесь только макросы экспорта/импорта и `jlong`. Ничего платформенного
 * сверх этого `jni.h` не требует.
 */
#ifndef _JAVASOFT_JNI_MD_H_
#define _JAVASOFT_JNI_MD_H_

#ifndef __has_attribute
  #define __has_attribute(x) 0
#endif

#ifndef JNIEXPORT
  #if (defined(__GNUC__) && ((__GNUC__ > 4) || (__GNUC__ == 4) && (__GNUC_MINOR__ > 2))) || __has_attribute(visibility)
    #ifdef ARM
      #define JNIEXPORT     __attribute__((externally_visible,visibility("default")))
    #else
      #define JNIEXPORT     __attribute__((visibility("default")))
    #endif
  #else
    #define JNIEXPORT
  #endif
#endif

#if (defined(__GNUC__) && ((__GNUC__ > 4) || (__GNUC__ == 4) && (__GNUC_MINOR__ > 2))) || __has_attribute(visibility)
  #ifdef ARM
    #define JNIIMPORT     __attribute__((externally_visible,visibility("default")))
  #else
    #define JNIIMPORT     __attribute__((visibility("default")))
  #endif
#else
  #define JNIIMPORT
#endif

#define JNICALL

typedef int jint;

#ifdef _LP64
typedef long jlong;
#else
typedef long long jlong;
#endif

typedef signed char jbyte;

#endif /* !_JAVASOFT_JNI_MD_H_ */
