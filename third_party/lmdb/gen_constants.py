#!/usr/bin/env python3
"""
Генератор Kotlin-констант из lmdb.h.

Зачем: коды возврата и флаги LMDB — это магия, которую нельзя переписывать
руками. Один сдвиг в цифре даёт «ключ не найден» вместо «база переполнена»,
и это выясняется в проде. Поэтому значения берутся из заголовка одиннадцатой
версии, а не из головы.

Запуск (из корня репозитория):
    python3 third_party/lmdb/gen_constants.py

Выход: lmdb/src/commonMain/kotlin/pw/binom/db/klmdb/LmdbConstants.kt
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HEADER = ROOT / "third_party/lmdb/lmdb.h"
OUT = ROOT / "lmdb/src/commonMain/kotlin/pw/binom/db/klmdb/LmdbConstants.kt"


def parse_defines(text):
    """#define MDB_X 0x4000 / (N) / N / (-N) -> dict.

    Флаги в lmdb.h записаны в шестнадцатеричном виде (`0x4000`), коды ошибок —
    в десятичном отрицательном. Оба вида обязаны разбираться, иначе половина
    таблицы молча остаётся пустой.
    """
    out = {}
    pat = r"^#define\s+(MDB_[A-Z0-9_]+)\s+\(?\s*(-?(?:0[xX][0-9a-fA-F]+|\d+))\s*\)?\s*$"
    for m in re.finditer(pat, text, re.M):
        out[m.group(1)] = int(m.group(2), 0)
    return out


def parse_enum(text, name):
    """Безымянный enum перед '} <name>;' -> dict имя->значение.

    Комментарии в lmdb.h занимают несколько строк, поэтому построчный разбор
    врёт: `MDB_FIRST_DUP, /**< Position at first data item of current key.`
    попадает в имя вместе с хвостом комментария, а следующая строка
    `* Only for #MDB_DUPSORT */` — в отдельное «имя». Комментарии вырезаются
    из тела целиком, до разбиения на строки.
    """
    idx = text.find("} " + name + ";")
    if idx < 0:
        return {}
    start = text.rfind("typedef enum", 0, idx)
    body = text[start:idx]
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)   # блочные, многострочные
    body = re.sub(r"//[^\n]*", "", body)                # строчные
    body = body.split("{", 1)[1] if "{" in body else body

    out, nxt = {}, 0
    for chunk in body.split(","):
        chunk = chunk.strip()
        if not chunk:
            continue
        chunk = " ".join(chunk.split())
        if "=" in chunk:
            k, v = chunk.split("=", 1)
            nxt = int(v.strip(), 0)
            out[k.strip()] = nxt
        else:
            out[chunk] = nxt
        nxt += 1
    return out


def kotlin_num(v):
    return str(v) if v >= 0 else f"-{-v}"


def emit(name, values, doc):
    lines = [f"    // ---- {doc}"]
    for k, v in values.items():
        lines.append(f"    const val {k} = {kotlin_num(v)}")
    return "\n".join(lines)


def main():
    text = HEADER.read_text(encoding="utf-8", errors="replace")

    defines = parse_defines(text)
    # Коды ошибок: от MDB_KEYEXIST до MDB_LAST_ERRCODE. Всё, что лежит в этом
    # диапазоне, — код возврата; флаги туда не попадают (они положительные).
    errors = {k: v for k, v in defines.items() if -30800 < v <= 0}
    env_flags = {k: v for k, v in defines.items()
                 if k in ("MDB_NOSUBDIR", "MDB_NOSYNC", "MDB_RDONLY", "MDB_NOMETASYNC",
                          "MDB_WRITEMAP", "MDB_MAPASYNC", "MDB_NOTLS", "MDB_NOLOCK",
                          "MDB_NORDAHEAD", "MDB_NOMEMINIT", "MDB_PREVSNAPSHOT",
                          "MDB_REMAP_CHUNKS")}
    dbi_flags = {k: v for k, v in defines.items()
                 if k in ("MDB_REVERSEKEY", "MDB_DUPSORT", "MDB_INTEGERKEY", "MDB_DUPFIXED",
                          "MDB_INTEGERDUP", "MDB_REVERSEDUP", "MDB_CREATE")}
    put_flags = {k: v for k, v in defines.items()
                 if k in ("MDB_NOOVERWRITE", "MDB_NODUPDATA", "MDB_CURRENT",
                          "MDB_RESERVE", "MDB_APPEND", "MDB_APPENDDUP", "MDB_MULTIPLE")}

    cursor_ops = parse_enum(text, "MDB_cursor_op")
    copy_flags = parse_enum(text, "MDB_copy_flags")

    # MDB_RDONLY уже в envFlags: у транзакции и окружения это ОДНА константа
    # 0x20000, и дублировать имя в одном object нельзя — Kotlin не даст двух
    # `const val` с одинаковым именем. Отдельная секция для txn поэтому пуста:
    # mdb_txn_begin принимает MDB_RDONLY из envFlags.
    txn_flags = {}

    parts = [
        "package pw.binom.db.klmdb",
        "",
        "/**",
        " * Константы LMDB, сгенерированные из `third_party/lmdb/lmdb.h`.",
        " *",
        " * ## Почему генерируются, а не написаны руками",
        " *",
        " * Коды возврата — это отрицательные числа в диапазоне -30799..-30769,",
        " * и перепутать два соседних значения проще, чем кажется: «ключ не найден»",
        " * и «транзакция не влезает в map size» различаются одной цифрой, а лечатся",
        " * совершенно по-разному. Поэтому числа берутся из заголовка скриптом",
        " * `third_party/lmdb/gen_constants.py`, а не переписываются вручную.",
        " *",
        " * ## Зачем вообще копия",
        " *",
        " * На native эти же числа приходят через cinterop, на JVM — через JNI как",
        " * голый `int`. Общий список значений делает контракт одинаковым на всех",
        " * платформах и не тащит C-типы в публичный API.",
        " *",
        " * **Файл сгенерирован. Правки будут перезаписаны.**",
        " */",
        "object LmdbConstants {",
        emit("errors", errors, "Коды возврата."),
        "",
        emit("envFlags", env_flags, "Флаги окружения (mdb_env_open)."),
        "",
        emit("txnFlags", txn_flags, "Флаги транзакции (mdb_txn_begin)."),
        "",
        emit("dbiFlags", dbi_flags, "Флаги базы (mdb_dbi_open)."),
        "",
        emit("putFlags", put_flags, "Флаги записи (mdb_put / mdb_cursor_put)."),
        "",
        emit("cursorOps", cursor_ops, "Операции курсора (mdb_cursor_get)."),
        "",
        emit("copyFlags", copy_flags, "Флаги копирования (mdb_env_copy2)."),
        "}",
        "",
    ]

    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(parts), encoding="utf-8")
    total = sum(len(x) for x in (errors, env_flags, dbi_flags, put_flags, cursor_ops))
    print(f"written {OUT.relative_to(ROOT)}: {total} констант")
    print(f"  errors={len(errors)} env={len(env_flags)} dbi={len(dbi_flags)} "
          f"put={len(put_flags)} cursor={len(cursor_ops)} copy={len(copy_flags)}")
    for key in ("MDB_SUCCESS", "MDB_NOTFOUND", "MDB_KEYEXIST", "MDB_MAP_FULL", "MDB_RDONLY"):
        if key in errors or key in env_flags:
            print(f"  {key} = {errors.get(key, env_flags.get(key))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
