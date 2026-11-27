#!/usr/bin/env python3
"""
Сверка сгенерированных констант с живым C.

Зачем: сгенерировать — половина дела. Вторая половина — доказать, что числа
в Kotlin совпадают с теми, что видит компилятор C. Скрипт компилирует
маленькую C-программу, печатающую значения через printf, и сравнивает их с
`LmdbConstants.kt`. Расхождение — падение с ненулевым кодом.

Запуск (из корня репозитория, нужен любой C-компилятор):
    python3 third_party/lmdb/verify_constants.py
"""
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
KT = ROOT / "lmdb/src/commonMain/kotlin/pw/binom/db/klmdb/LmdbConstants.kt"

NAMES = [
    # коды возврата
    "MDB_SUCCESS", "MDB_KEYEXIST", "MDB_NOTFOUND", "MDB_CORRUPTED", "MDB_PANIC",
    "MDB_VERSION_MISMATCH", "MDB_MAP_FULL", "MDB_DBS_FULL", "MDB_READERS_FULL",
    "MDB_BAD_TXN", "MDB_BAD_VALSIZE", "MDB_BAD_DBI", "MDB_INCOMPATIBLE",
    "MDB_MAP_RESIZED", "MDB_IS_READONLY", "MDB_ADDR_BUSY",
    # флаги окружения
    "MDB_NOSUBDIR", "MDB_NOSYNC", "MDB_RDONLY", "MDB_NOMETASYNC", "MDB_WRITEMAP",
    "MDB_MAPASYNC", "MDB_NOTLS", "MDB_NOLOCK", "MDB_NORDAHEAD", "MDB_NOMEMINIT",
    # флаги базы и записи
    "MDB_REVERSEKEY", "MDB_DUPSORT", "MDB_INTEGERKEY", "MDB_DUPFIXED",
    "MDB_INTEGERDUP", "MDB_REVERSEDUP", "MDB_CREATE",
    "MDB_NOOVERWRITE", "MDB_NODUPDATA", "MDB_CURRENT", "MDB_RESERVE",
    "MDB_APPEND", "MDB_APPENDDUP", "MDB_MULTIPLE",
    # операции курсора
    "MDB_FIRST", "MDB_FIRST_DUP", "MDB_GET_BOTH", "MDB_GET_BOTH_RANGE",
    "MDB_GET_CURRENT", "MDB_GET_MULTIPLE", "MDB_LAST", "MDB_LAST_DUP",
    "MDB_NEXT", "MDB_NEXT_DUP", "MDB_NEXT_MULTIPLE", "MDB_NEXT_NODUP",
    "MDB_PREV", "MDB_PREV_DUP", "MDB_PREV_NODUP", "MDB_SET", "MDB_SET_KEY",
    "MDB_SET_RANGE", "MDB_PREV_MULTIPLE",
]


def kotlin_values(path):
    text = path.read_text(encoding="utf-8")
    return {m.group(1): int(m.group(2))
            for m in re.finditer(r"const val (MDB_[A-Z0-9_]+) = (-?\d+)", text)}


def c_values(cc="cc"):
    body = "\n".join(
        f'    printf("{n}=%lld\\n", (long long)({n}));' for n in NAMES
    )
    src = (
        '#include <stdio.h>\n#include "lmdb.h"\n'
        "int main(void) {\n" + body + "\n    return 0;\n}\n"
    )
    with tempfile.TemporaryDirectory() as tmp:
        c_file = Path(tmp) / "v.c"
        exe = Path(tmp) / "v"
        c_file.write_text(src)
        subprocess.run(
            [cc, "-O0", "-I", str(ROOT / "third_party/lmdb"), "-o", str(exe), str(c_file)],
            check=True, capture_output=True,
        )
        out = subprocess.run([str(exe)], check=True, capture_output=True, text=True).stdout
    result = {}
    for line in out.strip().splitlines():
        k, v = line.split("=")
        result[k] = int(v)
    return result


def main():
    kt = kotlin_values(KT)
    c = c_values()
    bad = []
    for name in NAMES:
        if name not in kt:
            bad.append(f"{name}: нет в Kotlin")
        elif name not in c:
            bad.append(f"{name}: нет в C")
        elif kt[name] != c[name]:
            bad.append(f"{name}: Kotlin={kt[name]} C={c[name]}")
    if bad:
        print("РАСХОЖДЕНИЯ:")
        for b in bad:
            print("  " + b)
        return 1
    print(f"OK: {len(NAMES)} констант совпадают с живым C")
    return 0


if __name__ == "__main__":
    sys.exit(main())
