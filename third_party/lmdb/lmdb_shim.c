/*
 * klmdb shim — реализация. См. lmdb_shim.h о том, зачем этот слой нужен.
 *
 * Компилируется в один статический архив вместе с mdb.c и midl.c, поэтому
 * один и тот же объект линкуется и в Kotlin/Native-таргеты (через cinterop),
 * и в JVM-библиотеку (через JNI).
 */
#include "lmdb_shim.h"

#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <sys/stat.h>
#include <sys/types.h>
#if defined(_WIN32)
#  include <direct.h>
#endif

#include "lmdb.h"

#if defined(_MSC_VER)
#  define KLMDB_TLS __declspec(thread)
#else
#  define KLMDB_TLS _Thread_local
#endif

/* ------------------------------------------------------------------ слоты */

/*
 * Буферы вывода на поток. Четыре слота: ключ, значение, текст и запасной.
 * Растут по требованию и живут до конца потока — так чтение строки не
 * требует malloc/free на каждый вызов.
 */
typedef struct {
    unsigned char *data;
    size_t cap;
} klmdb_out;

static KLMDB_TLS klmdb_out g_out[4];

static unsigned char *out_reserve(int slot, size_t need) {
    if (slot < 0 || slot > 3) return NULL;
    klmdb_out *b = &g_out[slot];
    if (b->cap >= need && b->data) return b->data;
    /* Растём с запасом, чтобы серия строк одного размера не реаллоцировала. */
    size_t cap = b->cap ? b->cap : 64;
    while (cap < need) cap *= 2;
    unsigned char *p = (unsigned char *) realloc(b->data, cap);
    if (!p) return NULL;
    b->data = p;
    b->cap = cap;
    return p;
}

const unsigned char *klmdb_out_ptr(int slot) {
    if (slot < 0 || slot > 3) return NULL;
    return g_out[slot].data;
}

/* Копирует данные в слот и отдаёт указатель; длина — через out_len. */
static int out_write(int slot, const void *data, size_t len, klmdb_t *out_len) {
    if (out_len) *out_len = (klmdb_t) len;
    if (len == 0) return MDB_SUCCESS;
    unsigned char *p = out_reserve(slot, len);
    if (!p) return ENOMEM;
    memcpy(p, data, len);
    return MDB_SUCCESS;
}

/* ------------------------------------------------------------------ общее */

const char *klmdb_version(void) {
    return mdb_version(NULL, NULL, NULL);
}

const char *klmdb_strerror(int rc) {
    return mdb_strerror(rc);
}

klmdb_t klmdb_mkdirs(const char *path) {
    if (!path || !*path) return EINVAL;
    size_t len = strlen(path);
    char *buf = (char *) malloc(len + 1);
    if (!buf) return ENOMEM;
    memcpy(buf, path, len + 1);

    /* Срезаем хвостовые разделители, чтобы не пытаться создать "" */
    while (len > 1 && (buf[len - 1] == '/' || buf[len - 1] == '\\')) {
        buf[--len] = '\0';
    }

    for (size_t i = 1; i <= len; i++) {
        if (i < len && buf[i] != '/' && buf[i] != '\\') continue;
        char saved = buf[i];
        buf[i] = '\0';
        int rc = 0;
#if defined(_WIN32)
        rc = _mkdir(buf);
#else
        rc = mkdir(buf, 0777);
#endif
        if (rc != 0 && errno != EEXIST) {
            int err = errno;
            free(buf);
            return err;
        }
        buf[i] = saved;
    }
    free(buf);
    return MDB_SUCCESS;
}

/* -------------------------------------------------------------- окружение */

klmdb_t klmdb_env_create(void) {
    MDB_env *env = NULL;
    int rc = mdb_env_create(&env);
    if (rc != MDB_SUCCESS) return 0;
    return (klmdb_t) (intptr_t) env;
}

int klmdb_env_set_mapsize(klmdb_t env, klmdb_t size) {
    return mdb_env_set_mapsize((MDB_env *) (intptr_t) env, (size_t) size);
}

int klmdb_env_set_maxdbs(klmdb_t env, klmdb_t n) {
    return mdb_env_set_maxdbs((MDB_env *) (intptr_t) env, (MDB_dbi) n);
}

int klmdb_env_set_maxreaders(klmdb_t env, klmdb_t n) {
    return mdb_env_set_maxreaders((MDB_env *) (intptr_t) env, (unsigned int) n);
}

int klmdb_env_set_pagesize(klmdb_t env, klmdb_t n) {
    return mdb_env_set_pagesize((MDB_env *) (intptr_t) env, (unsigned int) n);
}

int klmdb_env_open(klmdb_t env, const char *path, klmdb_t flags, klmdb_t mode) {
    return mdb_env_open((MDB_env *) (intptr_t) env, path,
                        (unsigned int) flags, (mdb_mode_t) mode);
}

void klmdb_env_close(klmdb_t env) {
    mdb_env_close((MDB_env *) (intptr_t) env);
}

int klmdb_env_sync(klmdb_t env, int force) {
    return mdb_env_sync((MDB_env *) (intptr_t) env, force);
}

int klmdb_env_set_flags(klmdb_t env, klmdb_t flags, int onoff) {
    return mdb_env_set_flags((MDB_env *) (intptr_t) env, (unsigned int) flags, onoff);
}

int klmdb_env_get_maxkeysize(klmdb_t env) {
    return mdb_env_get_maxkeysize((MDB_env *) (intptr_t) env);
}

int klmdb_env_copy(klmdb_t env, const char *path, int compact) {
    return mdb_env_copy2((MDB_env *) (intptr_t) env, path,
                         compact ? MDB_CP_COMPACT : 0);
}

int klmdb_env_stat(klmdb_t env, klmdb_t *out6) {
    MDB_stat st;
    int rc = mdb_env_stat((MDB_env *) (intptr_t) env, &st);
    if (rc != MDB_SUCCESS || !out6) return rc;
    out6[0] = (klmdb_t) st.ms_psize;
    out6[1] = (klmdb_t) st.ms_depth;
    out6[2] = (klmdb_t) st.ms_branch_pages;
    out6[3] = (klmdb_t) st.ms_leaf_pages;
    out6[4] = (klmdb_t) st.ms_overflow_pages;
    out6[5] = (klmdb_t) st.ms_entries;
    return MDB_SUCCESS;
}

int klmdb_env_info(klmdb_t env, klmdb_t *out5) {
    MDB_envinfo info;
    int rc = mdb_env_info((MDB_env *) (intptr_t) env, &info);
    if (rc != MDB_SUCCESS || !out5) return rc;
    out5[0] = (klmdb_t) info.me_mapsize;
    out5[1] = (klmdb_t) info.me_last_pgno;
    out5[2] = (klmdb_t) info.me_last_txnid;
    out5[3] = (klmdb_t) info.me_maxreaders;
    out5[4] = (klmdb_t) info.me_numreaders;
    return MDB_SUCCESS;
}

const unsigned char *klmdb_env_get_path(klmdb_t env, klmdb_t *out_len) {
    const char *path = NULL;
    int rc = mdb_env_get_path((MDB_env *) (intptr_t) env, &path);
    if (rc != MDB_SUCCESS || !path) {
        if (out_len) *out_len = 0;
        return NULL;
    }
    out_write(KLMDB_SLOT_TEXT, path, strlen(path), out_len);
    return klmdb_out_ptr(KLMDB_SLOT_TEXT);
}

/* ------------------------------------------------------------- транзакция */

klmdb_t klmdb_txn_begin(klmdb_t env, klmdb_t parent, klmdb_t flags, int *out_rc) {
    MDB_txn *txn = NULL;
    int rc = mdb_txn_begin((MDB_env *) (intptr_t) env,
                           (MDB_txn *) (intptr_t) parent,
                           (unsigned int) flags, &txn);
    if (out_rc) *out_rc = rc;
    if (rc != MDB_SUCCESS) return 0;
    return (klmdb_t) (intptr_t) txn;
}

klmdb_t klmdb_txn_id(klmdb_t txn) {
    return (klmdb_t) mdb_txn_id((MDB_txn *) (intptr_t) txn);
}

int klmdb_txn_commit(klmdb_t txn) {
    return mdb_txn_commit((MDB_txn *) (intptr_t) txn);
}

void klmdb_txn_abort(klmdb_t txn) {
    mdb_txn_abort((MDB_txn *) (intptr_t) txn);
}

void klmdb_txn_reset(klmdb_t txn) {
    mdb_txn_reset((MDB_txn *) (intptr_t) txn);
}

int klmdb_txn_renew(klmdb_t txn) {
    return mdb_txn_renew((MDB_txn *) (intptr_t) txn);
}

/* ------------------------------------------------------------------ база */

int klmdb_dbi_open(klmdb_t txn, const char *name, klmdb_t flags, klmdb_t *out_dbi) {
    MDB_dbi dbi = 0;
    int rc = mdb_dbi_open((MDB_txn *) (intptr_t) txn, name, (unsigned int) flags, &dbi);
    if (rc == MDB_SUCCESS && out_dbi) *out_dbi = (klmdb_t) dbi;
    return rc;
}

void klmdb_dbi_close(klmdb_t env, klmdb_t dbi) {
    mdb_dbi_close((MDB_env *) (intptr_t) env, (MDB_dbi) dbi);
}

int klmdb_drop(klmdb_t txn, klmdb_t dbi, int del) {
    return mdb_drop((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, del);
}

int klmdb_stat(klmdb_t txn, klmdb_t dbi, klmdb_t *out6) {
    MDB_stat st;
    int rc = mdb_stat((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &st);
    if (rc != MDB_SUCCESS || !out6) return rc;
    out6[0] = (klmdb_t) st.ms_psize;
    out6[1] = (klmdb_t) st.ms_depth;
    out6[2] = (klmdb_t) st.ms_branch_pages;
    out6[3] = (klmdb_t) st.ms_leaf_pages;
    out6[4] = (klmdb_t) st.ms_overflow_pages;
    out6[5] = (klmdb_t) st.ms_entries;
    return MDB_SUCCESS;
}

/* -------------------------------------------------------- ключ-значение */

int klmdb_get(klmdb_t txn, klmdb_t dbi, const void *key, klmdb_t klen, klmdb_t *out_len) {
    MDB_val k, v;
    /*
     * Пустой ключ в LMDB недопустим (ключи от 1 байта), но для вызывающего это
     * не «ошибка ввода»: пустой ключ заведомо отсутствует. Возвращаем
     * MDB_NOTFOUND, чтобы слой выше отдал null, а не исключение — иначе
     * чтение по пустому ключу (легко получается из пустой строки/массива)
     * падало бы с EINVAL.
     */
    if (!key || klen <= 0) {
        if (out_len) *out_len = 0;
        return MDB_NOTFOUND;
    }
    k.mv_data = (void *) key;
    k.mv_size = (size_t) klen;
    int rc = mdb_get((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &k, &v);
    if (rc != MDB_SUCCESS) {
        if (out_len) *out_len = 0;
        return rc;
    }
    return out_write(KLMDB_SLOT_VALUE, v.mv_data, v.mv_size, out_len);
}

int klmdb_put(klmdb_t txn, klmdb_t dbi, const void *key, klmdb_t klen,
              const void *val, klmdb_t vlen, klmdb_t flags) {
    MDB_val k, v;
    /* Пустой ключ записать нельзя — это ошибка вызывающего, а не «нет данных».
     * Отдаём MDB_BAD_VALSIZE: текст ошибки объясняет причину. */
    if (!key || klen <= 0) return MDB_BAD_VALSIZE;
    k.mv_data = (void *) key;
    k.mv_size = (size_t) klen;
    v.mv_data = (void *) val;
    v.mv_size = (size_t) vlen;
    return mdb_put((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &k, &v,
                   (unsigned int) flags);
}

int klmdb_del(klmdb_t txn, klmdb_t dbi, const void *key, klmdb_t klen,
              const void *val, klmdb_t vlen) {
    MDB_val k, v;
    /* Удаление пустого ключа: удалять нечего — «не найдено», не ошибка. */
    if (!key || klen <= 0) return MDB_NOTFOUND;
    k.mv_data = (void *) key;
    k.mv_size = (size_t) klen;
    if (val) {
        v.mv_data = (void *) val;
        v.mv_size = (size_t) vlen;
        return mdb_del((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &k, &v);
    }
    return mdb_del((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &k, NULL);
}

/* ---------------------------------------------------------------- курсор */

klmdb_t klmdb_cursor_open(klmdb_t txn, klmdb_t dbi, int *out_rc) {
    MDB_cursor *cur = NULL;
    int rc = mdb_cursor_open((MDB_txn *) (intptr_t) txn, (MDB_dbi) dbi, &cur);
    if (out_rc) *out_rc = rc;
    if (rc != MDB_SUCCESS) return 0;
    return (klmdb_t) (intptr_t) cur;
}

void klmdb_cursor_close(klmdb_t cur) {
    mdb_cursor_close((MDB_cursor *) (intptr_t) cur);
}

int klmdb_cursor_renew(klmdb_t cur, klmdb_t txn) {
    return mdb_cursor_renew((MDB_txn *) (intptr_t) txn, (MDB_cursor *) (intptr_t) cur);
}

int klmdb_cursor_get(klmdb_t cur, int op,
                     const void *key, klmdb_t klen,
                     const void *val, klmdb_t vlen,
                     klmdb_t *out_klen, klmdb_t *out_vlen) {
    MDB_val k, v;
    k.mv_data = (void *) key;
    k.mv_size = (size_t) klen;
    v.mv_data = (void *) val;
    v.mv_size = (size_t) vlen;

    int rc = mdb_cursor_get((MDB_cursor *) (intptr_t) cur, &k, &v,
                            (MDB_cursor_op) op);
    if (rc != MDB_SUCCESS) {
        if (out_klen) *out_klen = 0;
        if (out_vlen) *out_vlen = 0;
        return rc;
    }
    /* MDB_SET и родственные операции возвращают ключ из базы, а не наш
     * входной буфер, поэтому копируем то, что реально лежит в курсоре. */
    out_write(KLMDB_SLOT_KEY, k.mv_data, k.mv_size, out_klen);
    return out_write(KLMDB_SLOT_VALUE, v.mv_data, v.mv_size, out_vlen);
}

klmdb_t klmdb_cursor_count(klmdb_t cur) {
    mdb_size_t n = 0;
    if (mdb_cursor_count((MDB_cursor *) (intptr_t) cur, &n) != MDB_SUCCESS) return -1;
    return (klmdb_t) n;
}

int klmdb_cursor_put(klmdb_t cur, const void *key, klmdb_t klen,
                     const void *val, klmdb_t vlen, klmdb_t flags) {
    MDB_val k, v;
    k.mv_data = (void *) key;
    k.mv_size = (size_t) klen;
    v.mv_data = (void *) val;
    v.mv_size = (size_t) vlen;
    return mdb_cursor_put((MDB_cursor *) (intptr_t) cur, &k, &v, (unsigned int) flags);
}

int klmdb_cursor_del(klmdb_t cur, klmdb_t flags) {
    return mdb_cursor_del((MDB_cursor *) (intptr_t) cur, (unsigned int) flags);
}
