/*
 * klmdb shim — единственный C-слой между LMDB и Kotlin.
 *
 * Зачем шим вообще нужен:
 *
 *   1. cinterop не должен видеть lmdb.h. Иначе в Kotlin протекают MDB_*
 *      структуры (MDB_val, MDB_stat) и C-enum'ы, которые в разных версиях
 *      cinterop отображаются в Kotlin по-разному. Здесь наружу торчат только
 *      klmdb_t (long long), const char* и const unsigned char*.
 *
 *   2. JNI-слой и cinterop обязаны ходить через ОДИН код. Логика работы с
 *      MDB_val, копирование байтов и разбор кодов возврата написана один раз
 *      здесь, а не дважды (в C для JNI и в Kotlin для native).
 *
 *   3. sizeof(size_t) != sizeof(long) на Windows (LLP64). Поэтому все размеры
 *      и хендлы — long long: он одинаково 64-битный на linux, apple и mingw,
 *      а на 32-битных таргетах (armv7, x86) значения всё равно влезают.
 *
 * Возврат байтов: функции чтения копируют результат в thread-local буфер и
 * отдают длину через out-параметр. Указатель на данные берётся klmdb_out_ptr
 * и ЖИВЁТ ДО СЛЕДУЮЩЕГО ВЫЗОВА В ЭТОМ ЖЕ ПОТОКЕ. Вызывающий копирует сразу
 * (Kotlin: readBytes), поэтому лишних malloc/free на каждую строку нет.
 */
#ifndef KLMDB_SHIM_H
#define KLMDB_SHIM_H

#ifdef __cplusplus
extern "C" {
#endif

/* Единый целочисленный тип для хендлов, размеров, кодов и dbi. */
typedef long long klmdb_t;

#if defined(_WIN32)
#  define KLMDB_EXPORT __declspec(dllexport)
#else
#  define KLMDB_EXPORT __attribute__((visibility("default")))
#endif

/* Слоты thread-local буферов вывода. */
#define KLMDB_SLOT_KEY   0
#define KLMDB_SLOT_VALUE 1
#define KLMDB_SLOT_TEXT  2

/* ---------------------------------------------------------------- общее */

KLMDB_EXPORT const char *klmdb_version(void);
KLMDB_EXPORT const char *klmdb_strerror(int rc);
KLMDB_EXPORT klmdb_t klmdb_mkdirs(const char *path);

/* ------------------------------------------------------------- окружение */

KLMDB_EXPORT klmdb_t klmdb_env_create(void);
KLMDB_EXPORT int klmdb_env_set_mapsize(klmdb_t env, klmdb_t size);
KLMDB_EXPORT int klmdb_env_set_maxdbs(klmdb_t env, klmdb_t n);
KLMDB_EXPORT int klmdb_env_set_maxreaders(klmdb_t env, klmdb_t n);
KLMDB_EXPORT int klmdb_env_set_pagesize(klmdb_t env, klmdb_t n);
KLMDB_EXPORT int klmdb_env_open(klmdb_t env, const char *path, klmdb_t flags, klmdb_t mode);
KLMDB_EXPORT void klmdb_env_close(klmdb_t env);
KLMDB_EXPORT int klmdb_env_sync(klmdb_t env, int force);
KLMDB_EXPORT int klmdb_env_set_flags(klmdb_t env, klmdb_t flags, int onoff);
KLMDB_EXPORT int klmdb_env_get_maxkeysize(klmdb_t env);
KLMDB_EXPORT int klmdb_env_copy(klmdb_t env, const char *path, int compact);

/* out: psize, depth, branchPages, leafPages, overflowPages, entries */
KLMDB_EXPORT int klmdb_env_stat(klmdb_t env, klmdb_t *out6);
/* out: mapSize, lastPgno, lastTxnId, maxReaders, numReaders */
KLMDB_EXPORT int klmdb_env_info(klmdb_t env, klmdb_t *out5);
/* Путь окружения; длина — через out_len, данные — slot KLMDB_SLOT_TEXT. */
KLMDB_EXPORT const unsigned char *klmdb_env_get_path(klmdb_t env, klmdb_t *out_len);

/* ------------------------------------------------------------ транзакция */

KLMDB_EXPORT klmdb_t klmdb_txn_begin(klmdb_t env, klmdb_t parent, klmdb_t flags, int *out_rc);
KLMDB_EXPORT klmdb_t klmdb_txn_id(klmdb_t txn);
KLMDB_EXPORT int klmdb_txn_commit(klmdb_t txn);
KLMDB_EXPORT void klmdb_txn_abort(klmdb_t txn);
KLMDB_EXPORT void klmdb_txn_reset(klmdb_t txn);
KLMDB_EXPORT int klmdb_txn_renew(klmdb_t txn);

/* --------------------------------------------------------------- база */

KLMDB_EXPORT int klmdb_dbi_open(klmdb_t txn, const char *name, klmdb_t flags, klmdb_t *out_dbi);
KLMDB_EXPORT void klmdb_dbi_close(klmdb_t env, klmdb_t dbi);
KLMDB_EXPORT int klmdb_drop(klmdb_t txn, klmdb_t dbi, int del);

/* Статистика конкретной базы внутри транзакции.
 * out: psize, depth, branchPages, leafPages, overflowPages, entries.
 * В отличие от klmdb_env_stat (главная база), считает записи именно этого
 * дерева: у именованной базы своя B-tree, и её размер не виден из метастраницы
 * окружения. */
KLMDB_EXPORT int klmdb_stat(klmdb_t txn, klmdb_t dbi, klmdb_t *out6);

/* ------------------------------------------------------- ключ-значение */

/* Значение читается в slot KLMDB_SLOT_VALUE, длина — out_len.
 * MDB_NOTFOUND возвращается как код, а не как исключение: «нет ключа» —
 * нормальный ответ, а не сбой. */
KLMDB_EXPORT int klmdb_get(klmdb_t txn, klmdb_t dbi,
                           const void *key, klmdb_t klen, klmdb_t *out_len);

KLMDB_EXPORT int klmdb_put(klmdb_t txn, klmdb_t dbi,
                           const void *key, klmdb_t klen,
                           const void *val, klmdb_t vlen, klmdb_t flags);

/* val == NULL — удалить ключ целиком вместе со всеми дублями. */
KLMDB_EXPORT int klmdb_del(klmdb_t txn, klmdb_t dbi,
                           const void *key, klmdb_t klen,
                           const void *val, klmdb_t vlen);

/* --------------------------------------------------------------- курсор */

KLMDB_EXPORT klmdb_t klmdb_cursor_open(klmdb_t txn, klmdb_t dbi, int *out_rc);
KLMDB_EXPORT void klmdb_cursor_close(klmdb_t cur);
KLMDB_EXPORT int klmdb_cursor_renew(klmdb_t cur, klmdb_t txn);

/* Ключ уходит в slot KLMDB_SLOT_KEY, значение — в KLMDB_SLOT_VALUE.
 * key/val на входе нужны для MDB_SET, MDB_SET_KEY, MDB_SET_RANGE,
 * MDB_GET_BOTH, MDB_GET_BOTH_RANGE; для остальных операций — NULL. */
KLMDB_EXPORT int klmdb_cursor_get(klmdb_t cur, int op,
                                  const void *key, klmdb_t klen,
                                  const void *val, klmdb_t vlen,
                                  klmdb_t *out_klen, klmdb_t *out_vlen);

KLMDB_EXPORT klmdb_t klmdb_cursor_count(klmdb_t cur);

KLMDB_EXPORT int klmdb_cursor_put(klmdb_t cur,
                                  const void *key, klmdb_t klen,
                                  const void *val, klmdb_t vlen, klmdb_t flags);

KLMDB_EXPORT int klmdb_cursor_del(klmdb_t cur, klmdb_t flags);

/* Данные из thread-local слота. Живут до следующего вызова в этом потоке. */
KLMDB_EXPORT const unsigned char *klmdb_out_ptr(int slot);

#ifdef __cplusplus
}
#endif

#endif /* KLMDB_SHIM_H */
