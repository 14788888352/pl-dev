"""Private stdin/stdout protocol for the JVM Store test; SQLite is always :memory:."""
from __future__ import annotations

import base64
import sqlite3
import sys


def decode(value: str):
    tag, payload = value[:1], value[1:]
    if tag == "N":
        return None
    if tag == "I":
        return int(payload)
    data = base64.b64decode(payload)
    return data if tag == "B" else data.decode("utf-8")


def encode(value):
    if value is None:
        return "N"
    if isinstance(value, int):
        return "I" + str(value)
    if isinstance(value, bytes):
        return "B" + base64.b64encode(value).decode("ascii")
    return "S" + base64.b64encode(str(value).encode("utf-8")).decode("ascii")


def main():
    connection = sqlite3.connect(":memory:")
    for line in sys.stdin:
        parts = line.rstrip("\n").split("\t")
        try:
            if parts[0] == "RESET":
                connection.close()
                connection = sqlite3.connect(":memory:")
                print("OK\t0\t0", flush=True)
                continue
            sql = base64.b64decode(parts[1]).decode("utf-8")
            if parts[0] == "Q" and not sql.startswith("SELECT "):
                raise AssertionError("Production Store attempted a non-SELECT")
            cursor = connection.execute(sql, tuple(decode(value) for value in parts[2:]))
            rows = cursor.fetchall()
            columns = len(cursor.description or ())
            print(f"OK\t{columns}\t{len(rows)}")
            for row in rows:
                print("\t".join(encode(value) for value in row))
            cursor.close()
            sys.stdout.flush()
        except Exception as error:
            print("ERR\t" + encode(type(error).__name__ + ": " + str(error)), flush=True)
    connection.close()


if __name__ == "__main__":
    main()
