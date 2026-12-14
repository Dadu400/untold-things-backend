#!/usr/bin/env python3
"""
One-off copy of all data from the old SQL Server (RDS) database into the new Postgres.

Only SELECTs on the source (its transaction is rolled back at the end). On the target,
everything happens in ONE transaction that is committed only after every table matches the
source: row count, max id and a SHA-256 over every column of every row. Ids, timestamps
(epoch ms) and the product ids inside orders.bought_products are copied unchanged.

It refuses to run (nothing written) if the source has any table or column it does not map,
or text Postgres cannot store (NUL characters), so nothing is dropped or altered silently.

Usage (both databases reachable, e.g. through SSH tunnels):

    pip install pymssql 'psycopg[binary]'
    export MSSQL_URL='mssql://user@127.0.0.1:1433/untold_things'      # password is prompted for
    export PG_URL='postgresql://untold@127.0.0.1:5432/untold_things'   # password is prompted for

    python3 scripts/migrate_mssql_to_pg.py inspect     # show source tables, columns, counts
    python3 scripts/migrate_mssql_to_pg.py copy        # copy + verify (refuses a non-empty target)
    python3 scripts/migrate_mssql_to_pg.py copy --replace   # rehearsal: empty the target first

`inspect` prints table/column names and counts only, never row contents.

The target schema must already exist: start the new backend once (Flyway creates it).
"""
import getpass
import hashlib
import json
import os
import sys
from urllib.parse import unquote, urlparse

import psycopg
import pymssql

# table -> columns, in the order the entities define them. "id" first.
TABLES = {
    "untold_message": ["id", "message_to", "message", "timestamp", "likes", "shares", "message_status"],
    "product": ["id", "name", "description", "price", "category"],
    "orders": ["id", "name", "phone_number", "address", "city", "bought_products"],
}
IDENTITY_TABLES = ["untold_message", "orders"]  # product ids are assigned by hand


# Hibernate-managed tables on the source that are expected but not data to migrate.
IGNORED_SOURCE_TABLES = set()


def password_for(url, label):
    return unquote(url.password) if url.password else getpass.getpass(f"{label} password: ")


def mssql_connect():
    u = urlparse(os.environ["MSSQL_URL"])
    return pymssql.connect(server=u.hostname, port=u.port or 1433, user=unquote(u.username),
                           password=password_for(u, f"SQL Server {u.username}"),
                           database=u.path.lstrip("/"), charset="UTF-8", login_timeout=15)


def pg_connect():
    u = urlparse(os.environ["PG_URL"])
    return psycopg.connect(host=u.hostname, port=u.port or 5432, user=unquote(u.username),
                           password=password_for(u, f"Postgres {u.username}"),
                           dbname=u.path.lstrip("/"), connect_timeout=15)


def describe_source(src):
    cur = src.cursor()
    cur.execute("SELECT @@SERVERNAME, DB_NAME(), CAST(SERVERPROPERTY('ProductVersion') AS NVARCHAR(50)), "
                "CAST(SERVERPROPERTY('Edition') AS NVARCHAR(100))")
    server, db, version, edition = cur.fetchone()
    print(f"source: server {server}, database {db}, SQL Server {version} ({edition})")


def unmapped(tables):
    """Source tables/columns the copy would not carry over."""
    problems = []
    for table, cols in tables.items():
        if table in IGNORED_SOURCE_TABLES:
            continue
        if table not in TABLES:
            problems.append(f"table {table} is not migrated")
            continue
        for name, *_ in cols:
            if name not in TABLES[table]:
                problems.append(f"column {table}.{name} is not migrated")
        for name in TABLES[table]:
            if name not in [c[0] for c in cols]:
                problems.append(f"column {table}.{name} is missing in the source")
    for table in TABLES:
        if table not in tables:
            problems.append(f"table {table} is missing in the source")
    return problems


def source_tables(src):
    cur = src.cursor()
    cur.execute("SELECT c.TABLE_NAME, c.COLUMN_NAME, c.DATA_TYPE, c.CHARACTER_MAXIMUM_LENGTH "
                "FROM INFORMATION_SCHEMA.COLUMNS c JOIN INFORMATION_SCHEMA.TABLES t "
                "ON t.TABLE_SCHEMA = c.TABLE_SCHEMA AND t.TABLE_NAME = c.TABLE_NAME "
                "WHERE t.TABLE_TYPE = 'BASE TABLE' ORDER BY c.TABLE_NAME, c.ORDINAL_POSITION")
    tables = {}
    for table, column, dtype, length in cur.fetchall():
        tables.setdefault(table, []).append((column, dtype, length))
    return tables


def quote_ms(name):
    return f"[{name}]"


def quote_pg(name):
    return f'"{name}"'


def find_nul(rows, table, columns):
    """Postgres text cannot hold NUL characters; SQL Server can. Report every place."""
    return [f"{table}.{columns[i]} id={row[0]}" for row in rows
            for i, v in enumerate(row) if isinstance(v, str) and "\x00" in v]


def norm(value):
    """Canonical form for the checksum, identical for both drivers."""
    if value is None:
        return None
    if isinstance(value, float):
        return repr(value)
    if isinstance(value, bool):
        return int(value)
    return value if isinstance(value, (int, str)) else str(value)


def checksum(rows):
    h = hashlib.sha256()
    for row in rows:
        h.update(json.dumps([norm(v) for v in row], ensure_ascii=False).encode())
        h.update(b"\n")
    return h.hexdigest()


def read_source(src, table, columns):
    cur = src.cursor()
    cur.execute(f"SELECT {', '.join(quote_ms(c) for c in columns)} FROM {quote_ms(table)} ORDER BY [id]")
    return [tuple(r) for r in cur.fetchall()]


def inspect():
    with mssql_connect() as src:
        describe_source(src)
        tables = source_tables(src)
        for table, cols in tables.items():
            cur = src.cursor()
            cur.execute(f"SELECT COUNT(*), MAX([id]) FROM {quote_ms(table)}" if any(c[0] == "id" for c in cols)
                        else f"SELECT COUNT(*), NULL FROM {quote_ms(table)}")
            count, max_id = cur.fetchone()
            wanted = TABLES.get(table)
            print(f"\n{table}: {count} rows, max id {max_id}" + ("" if wanted else "   <-- NOT migrated"))
            for name, dtype, length in cols:
                mark = "" if not wanted or name in wanted else "   <-- extra column, not migrated"
                print(f"  {name:<18} {dtype}{f'({length})' if length else ''}{mark}")
            for name in wanted or []:
                if name not in [c[0] for c in cols]:
                    print(f"  {name:<18} MISSING in source")
        if "message_status" in [c[0] for c in tables.get("untold_message", [])]:
            cur = src.cursor()
            cur.execute("SELECT message_status, COUNT(*) FROM untold_message GROUP BY message_status ORDER BY 1")
            print("\nuntold_message.message_status (0 PENDING, 1 APPROVED, 2 REJECTED):", cur.fetchall())
        # Non-Unicode columns turn Georgian into '?': show how many rows look affected.
        for table, col in [("orders", "name"), ("orders", "address"), ("orders", "city"), ("product", "name")]:
            if table in tables:
                cur = src.cursor()
                cur.execute(f"SELECT COUNT(*) FROM {quote_ms(table)} WHERE {quote_ms(col)} LIKE '%??%'")
                n = cur.fetchone()[0]
                if n:
                    print(f"note: {table}.{col} has {n} row(s) containing '??' (Georgian already lost on SQL Server)")
        problems = unmapped(tables)
        print("\n" + ("copy would REFUSE to run:\n  " + "\n  ".join(problems) if problems
                      else "all source tables and columns are mapped; copy can run"))
        src.rollback()


def copy(replace):
    with mssql_connect() as src, pg_connect() as dst:
        describe_source(src)
        problems = unmapped(source_tables(src))
        if problems:
            sys.exit("refusing to copy, the source has data this script does not map:\n  " + "\n  ".join(problems))
        with dst.cursor() as cur:
            for table in TABLES:
                cur.execute(f"SELECT COUNT(*) FROM {quote_pg(table)}")
                n = cur.fetchone()[0]
                if n and not replace:
                    sys.exit(f"target table {table} already has {n} rows; use --replace only for rehearsals")
            if replace:
                cur.execute("TRUNCATE untold_message, product, orders RESTART IDENTITY")

            report = []
            for table, columns in TABLES.items():
                rows = read_source(src, table, columns)
                bad = find_nul(rows, table, columns)
                if bad:
                    dst.rollback()
                    sys.exit("refusing to copy, NUL characters Postgres cannot store:\n  " + "\n  ".join(bad))
                with cur.copy(f"COPY {quote_pg(table)} ({', '.join(quote_pg(c) for c in columns)}) FROM STDIN") as cp:
                    for row in rows:
                        cp.write_row(row)

                cur.execute(f"SELECT {', '.join(quote_pg(c) for c in columns)} FROM {quote_pg(table)} ORDER BY id")
                copied = cur.fetchall()
                src_sum, dst_sum = checksum(rows), checksum(copied)
                src_max = max((r[0] for r in rows), default=None)
                dst_max = max((r[0] for r in copied), default=None)
                ok = len(rows) == len(copied) and src_max == dst_max and src_sum == dst_sum
                report.append((table, len(rows), len(copied), src_max, dst_max, src_sum[:12], dst_sum[:12], ok))

            for table in IDENTITY_TABLES:
                cur.execute(f"SELECT setval(pg_get_serial_sequence('{table}', 'id'), "
                            f"COALESCE((SELECT MAX(id) FROM {quote_pg(table)}), 0) + 1, false)")

            print(f"{'table':<16}{'source':>8}{'target':>8}{'src max':>9}{'dst max':>9}  checksum src/dst")
            for t, sn, dn, sm, dm, ss, ds, ok in report:
                print(f"{t:<16}{sn:>8}{dn:>8}{str(sm):>9}{str(dm):>9}  {ss} / {ds}  {'OK' if ok else 'MISMATCH'}")

            if not all(r[-1] for r in report):
                dst.rollback()
                sys.exit("MISMATCH: nothing was committed")
        dst.commit()
        src.rollback()
        print("committed; identity sequences moved past max(id)")


if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in ("inspect", "copy"):
        sys.exit(__doc__)
    if sys.argv[1] == "inspect":
        inspect()
    else:
        copy("--replace" in sys.argv[2:])
