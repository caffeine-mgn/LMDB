/*
 * JNI-мост klmdb.
 *
 * Правило этого файла: НИКАКОЙ логики, кроме перевода типов. Всё, что можно
 * сделать в C-шиме, делается в C-шиме (lmdb_shim.c), потому что тот же код
 * обслуживает и Kotlin/Native. Здесь только JNI-типы: jlong, jbyteArray,
 * jstring.
 *
 * Хендлы — jlong (intptr_t). На 32-битных ABI указатель влезает в jlong
 * без потерь.
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "lmdb_shim.h"

/* ------------------------------------------------------------------ утилиты */

/* Конвертирует jstring в UTF-8 C-строку. Возвращает NULL для NULL-входа.
 * Память освобождает вызывающий через free(). */
static char *to_cstr(JNIEnv *env, jstring s) {
    if (!s) return NULL;
    const char *chars = (*env)->GetStringUTFChars(env, s, NULL);
    if (!chars) return NULL;
    size_t len = strlen(chars);
    char *out = (char *) malloc(len + 1);
    if (out) memcpy(out, chars, len + 1);
    (*env)->ReleaseStringUTFChars(env, s, chars);
    return out;
}

/* Копирует байты Java-массива в выделенный буфер. NULL для NULL или пустого. */
static unsigned char *bytes_dup(JNIEnv *env, jbyteArray arr, jlong *out_len) {
    if (!arr) {
        if (out_len) *out_len = 0;
        return NULL;
    }
    jsize len = (*env)->GetArrayLength(env, arr);
    if (out_len) *out_len = (jlong) len;
    if (len <= 0) return NULL;
    unsigned char *buf = (unsigned char *) malloc((size_t) len);
    if (!buf) return NULL;
    (*env)->GetByteArrayRegion(env, arr, 0, len, (jbyte *) buf);
    return buf;
}

/* Заполняет jlongArray из C-массива. */
static void fill_long_array(JNIEnv *env, jlongArray target, const klmdb_t *src, int n) {
    if (!target) return;
    jlong tmp[8];
    if (n > 8) n = 8;
    for (int i = 0; i < n; i++) tmp[i] = (jlong) src[i];
    (*env)->SetLongArrayRegion(env, target, 0, n, tmp);
}

static void fill_int_array(JNIEnv *env, jintArray target, int value) {
    if (!target) return;
    jint v = (jint) value;
    (*env)->SetIntArrayRegion(env, target, 0, 1, &v);
}

/* ------------------------------------------------------------------ общее */

JNIEXPORT jstring JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_version(JNIEnv *env, jclass clazz) {
    (void) clazz;
    return (*env)->NewStringUTF(env, klmdb_version());
}

JNIEXPORT jstring JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_strError(JNIEnv *env, jclass clazz, jint code) {
    (void) clazz;
    const char *msg = klmdb_strerror((int) code);
    if (!msg) return (*env)->NewStringUTF(env, "");
    /* mdb_strerror может вернуть не-ASCII в локали, но у нас он ASCII. */
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_mkdirs(JNIEnv *env, jclass clazz, jstring path) {
    (void) clazz;
    char *p = to_cstr(env, path);
    if (!p) return 22; /* EINVAL */
    klmdb_t rc = klmdb_mkdirs(p);
    free(p);
    return (jint) rc;
}

/* -------------------------------------------------------------- окружение */

JNIEXPORT jlong JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envCreate(JNIEnv *env, jclass clazz) {
    (void) env; (void) clazz;
    return (jlong) klmdb_env_create();
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envSetMapSize(JNIEnv *env, jclass clazz,
                                                   jlong h, jlong size) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_set_mapsize((klmdb_t) h, (klmdb_t) size);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envSetMaxDbs(JNIEnv *env, jclass clazz,
                                                  jlong h, jint n) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_set_maxdbs((klmdb_t) h, (klmdb_t) n);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envSetMaxReaders(JNIEnv *env, jclass clazz,
                                                      jlong h, jint n) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_set_maxreaders((klmdb_t) h, (klmdb_t) n);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envSetPageSize(JNIEnv *env, jclass clazz,
                                                    jlong h, jint n) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_set_pagesize((klmdb_t) h, (klmdb_t) n);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envOpen(JNIEnv *env, jclass clazz,
                                             jlong h, jstring path,
                                             jint flags, jint mode) {
    (void) clazz;
    char *p = to_cstr(env, path);
    if (!p) return 22;
    jint rc = (jint) klmdb_env_open((klmdb_t) h, p, (klmdb_t) flags, (klmdb_t) mode);
    free(p);
    return rc;
}

JNIEXPORT void JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envClose(JNIEnv *env, jclass clazz, jlong h) {
    (void) env; (void) clazz;
    klmdb_env_close((klmdb_t) h);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envSync(JNIEnv *env, jclass clazz,
                                             jlong h, jboolean force) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_sync((klmdb_t) h, force ? 1 : 0);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envGetMaxKeySize(JNIEnv *env, jclass clazz, jlong h) {
    (void) env; (void) clazz;
    return (jint) klmdb_env_get_maxkeysize((klmdb_t) h);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envCopy(JNIEnv *env, jclass clazz,
                                             jlong h, jstring path, jboolean compact) {
    (void) clazz;
    char *p = to_cstr(env, path);
    if (!p) return 22;
    jint rc = (jint) klmdb_env_copy((klmdb_t) h, p, compact ? 1 : 0);
    free(p);
    return rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envStat(JNIEnv *env, jclass clazz,
                                             jlong h, jlongArray out) {
    (void) clazz;
    klmdb_t buf[6];
    int rc = (int) klmdb_env_stat((klmdb_t) h, buf);
    if (rc == 0) fill_long_array(env, out, buf, 6);
    return (jint) rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envInfo(JNIEnv *env, jclass clazz,
                                             jlong h, jlongArray out) {
    (void) clazz;
    klmdb_t buf[5];
    int rc = (int) klmdb_env_info((klmdb_t) h, buf);
    if (rc == 0) fill_long_array(env, out, buf, 5);
    return (jint) rc;
}

JNIEXPORT jstring JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_envGetPath(JNIEnv *env, jclass clazz, jlong h) {
    (void) clazz;
    klmdb_t len = 0;
    const unsigned char *p = klmdb_env_get_path((klmdb_t) h, &len);
    if (!p || len <= 0) return (*env)->NewStringUTF(env, "");
    /* Путь — байты в кодировке ОС; на практике ASCII/UTF-8. */
    char *tmp = (char *) malloc((size_t) len + 1);
    if (!tmp) return (*env)->NewStringUTF(env, "");
    memcpy(tmp, p, (size_t) len);
    tmp[len] = '\0';
    jstring result = (*env)->NewStringUTF(env, tmp);
    free(tmp);
    return result;
}

/* ------------------------------------------------------------ транзакции */

JNIEXPORT jlong JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnBegin(JNIEnv *env, jclass clazz,
                                              jlong h, jlong parent,
                                              jint flags, jintArray rcOut) {
    (void) clazz;
    int rc = 0;
    klmdb_t txn = klmdb_txn_begin((klmdb_t) h, (klmdb_t) parent, (klmdb_t) flags, &rc);
    fill_int_array(env, rcOut, rc);
    return (jlong) txn;
}

JNIEXPORT jlong JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnId(JNIEnv *env, jclass clazz, jlong txn) {
    (void) env; (void) clazz;
    return (jlong) klmdb_txn_id((klmdb_t) txn);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnCommit(JNIEnv *env, jclass clazz, jlong txn) {
    (void) env; (void) clazz;
    return (jint) klmdb_txn_commit((klmdb_t) txn);
}

JNIEXPORT void JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnAbort(JNIEnv *env, jclass clazz, jlong txn) {
    (void) env; (void) clazz;
    klmdb_txn_abort((klmdb_t) txn);
}

JNIEXPORT void JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnReset(JNIEnv *env, jclass clazz, jlong txn) {
    (void) env; (void) clazz;
    klmdb_txn_reset((klmdb_t) txn);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_txnRenew(JNIEnv *env, jclass clazz, jlong txn) {
    (void) env; (void) clazz;
    return (jint) klmdb_txn_renew((klmdb_t) txn);
}

/* ------------------------------------------------------------------- базы */

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_dbiOpen(JNIEnv *env, jclass clazz,
                                             jlong txn, jstring name,
                                             jint flags, jlongArray outDbi) {
    (void) clazz;
    char *p = to_cstr(env, name);
    klmdb_t dbi = 0;
    int rc = (int) klmdb_dbi_open((klmdb_t) txn, p, (klmdb_t) flags, &dbi);
    free(p);
    if (rc == 0) fill_long_array(env, outDbi, &dbi, 1);
    return (jint) rc;
}

JNIEXPORT void JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_dbiClose(JNIEnv *env, jclass clazz,
                                              jlong h, jlong dbi) {
    (void) env; (void) clazz;
    klmdb_dbi_close((klmdb_t) h, (klmdb_t) dbi);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_stat(JNIEnv *env, jclass clazz,
                                          jlong txn, jlong dbi, jlongArray out) {
    (void) clazz;
    klmdb_t buf[6];
    int rc = (int) klmdb_stat((klmdb_t) txn, (klmdb_t) dbi, buf);
    if (rc == 0) fill_long_array(env, out, buf, 6);
    return (jint) rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_drop(JNIEnv *env, jclass clazz,
                                          jlong txn, jlong dbi, jboolean del) {
    (void) env; (void) clazz;
    return (jint) klmdb_drop((klmdb_t) txn, (klmdb_t) dbi, del ? 1 : 0);
}

/* ---------------------------------------------------------- ключ-значение */

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_get(JNIEnv *env, jclass clazz,
                                         jlong txn, jlong dbi,
                                         jbyteArray key, jlongArray outLen) {
    (void) clazz;
    jlong klen = 0;
    unsigned char *k = bytes_dup(env, key, &klen);
    klmdb_t vlen = 0;
    int rc = (int) klmdb_get((klmdb_t) txn, (klmdb_t) dbi, k, klen, &vlen);
    free(k);
    if (rc == 0) {
        klmdb_t tmp[1];
        tmp[0] = vlen;
        fill_long_array(env, outLen, tmp, 1);
    }
    return (jint) rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_put(JNIEnv *env, jclass clazz,
                                         jlong txn, jlong dbi,
                                         jbyteArray key, jbyteArray value, jint flags) {
    (void) clazz;
    jlong klen = 0, vlen = 0;
    unsigned char *k = bytes_dup(env, key, &klen);
    unsigned char *v = bytes_dup(env, value, &vlen);
    int rc = (int) klmdb_put((klmdb_t) txn, (klmdb_t) dbi, k, klen, v, vlen,
                             (klmdb_t) flags);
    free(k);
    free(v);
    return (jint) rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_del(JNIEnv *env, jclass clazz,
                                         jlong txn, jlong dbi,
                                         jbyteArray key, jbyteArray value) {
    (void) clazz;
    jlong klen = 0, vlen = 0;
    unsigned char *k = bytes_dup(env, key, &klen);
    unsigned char *v = bytes_dup(env, value, &vlen);
    int rc = (int) klmdb_del((klmdb_t) txn, (klmdb_t) dbi, k, klen, v, vlen);
    free(k);
    free(v);
    return (jint) rc;
}

/* --------------------------------------------------------------- курсоры */

JNIEXPORT jlong JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorOpen(JNIEnv *env, jclass clazz,
                                                jlong txn, jlong dbi, jintArray rcOut) {
    (void) clazz;
    int rc = 0;
    klmdb_t cur = klmdb_cursor_open((klmdb_t) txn, (klmdb_t) dbi, &rc);
    fill_int_array(env, rcOut, rc);
    return (jlong) cur;
}

JNIEXPORT void JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorClose(JNIEnv *env, jclass clazz, jlong cur) {
    (void) env; (void) clazz;
    klmdb_cursor_close((klmdb_t) cur);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorRenew(JNIEnv *env, jclass clazz,
                                                 jlong cur, jlong txn) {
    (void) env; (void) clazz;
    return (jint) klmdb_cursor_renew((klmdb_t) cur, (klmdb_t) txn);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorGet(JNIEnv *env, jclass clazz,
                                               jlong cur, jint op,
                                               jbyteArray key, jbyteArray value,
                                               jlongArray outLen) {
    (void) clazz;
    jlong klen = 0, vlen = 0;
    unsigned char *k = bytes_dup(env, key, &klen);
    unsigned char *v = bytes_dup(env, value, &vlen);
    klmdb_t rk = 0, rv = 0;
    int rc = (int) klmdb_cursor_get((klmdb_t) cur, (int) op, k, klen, v, vlen, &rk, &rv);
    free(k);
    free(v);
    if (rc == 0) {
        klmdb_t tmp[2];
        tmp[0] = rk;
        tmp[1] = rv;
        fill_long_array(env, outLen, tmp, 2);
    }
    return (jint) rc;
}

JNIEXPORT jlong JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorCount(JNIEnv *env, jclass clazz, jlong cur) {
    (void) env; (void) clazz;
    return (jlong) klmdb_cursor_count((klmdb_t) cur);
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorPut(JNIEnv *env, jclass clazz,
                                               jlong cur, jbyteArray key,
                                               jbyteArray value, jint flags) {
    (void) clazz;
    jlong klen = 0, vlen = 0;
    unsigned char *k = bytes_dup(env, key, &klen);
    unsigned char *v = bytes_dup(env, value, &vlen);
    int rc = (int) klmdb_cursor_put((klmdb_t) cur, k, klen, v, vlen, (klmdb_t) flags);
    free(k);
    free(v);
    return (jint) rc;
}

JNIEXPORT jint JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_cursorDel(JNIEnv *env, jclass clazz,
                                               jlong cur, jint flags) {
    (void) env; (void) clazz;
    return (jint) klmdb_cursor_del((klmdb_t) cur, (klmdb_t) flags);
}

/* ------------------------------------------------------------------ слоты */

JNIEXPORT jbyteArray JNICALL
Java_pw_binom_db_klmdb_JvmLmdbNative_outBytes(JNIEnv *env, jclass clazz,
                                              jint slot, jlong len) {
    (void) clazz;
    if (len <= 0) return (*env)->NewByteArray(env, 0);
    const unsigned char *p = klmdb_out_ptr((int) slot);
    if (!p) return (*env)->NewByteArray(env, 0);
    jbyteArray result = (*env)->NewByteArray(env, (jsize) len);
    if (!result) return NULL;
    (*env)->SetByteArrayRegion(env, result, 0, (jsize) len, (const jbyte *) p);
    return result;
}
