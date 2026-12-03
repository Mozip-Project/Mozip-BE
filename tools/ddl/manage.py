"""Manual PostgreSQL DDL application with checksums, ordered history and verified adoption."""
import argparse
import hashlib
import json
import os
from pathlib import Path

from schema import SIGNATURE_SQL, digest

DDL = Path(__file__).resolve().parents[2] / "db/ddl"
HISTORY = """
CREATE TABLE IF NOT EXISTS mozip_ddl_history (
 filename text PRIMARY KEY, sha256 char(64) NOT NULL,
 applied_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 applied_by text NOT NULL DEFAULT current_user,
 method text NOT NULL CHECK (method IN ('apply','baseline'))
)
"""


def manifest():
    return {path.name: hashlib.sha256(path.read_text(encoding="utf-8").encode()).hexdigest()
            for path in sorted(DDL.glob("*.sql"))}


def check_history(files, history):
    for name, checksum in history.items():
        if files.get(name) != checksum:
            raise ValueError(f"Applied DDL was removed or changed: {name}")
    pending = [name for name in files if name not in history]
    if history and pending and min(pending) < max(history):
        raise ValueError("A lower-numbered DDL is missing from the applied history")
    return pending


def read_history(connection):
    if connection.execute("SELECT to_regclass('public.mozip_ddl_history')").fetchone()[0] is None:
        return {}
    return dict(connection.execute("SELECT filename, sha256 FROM mozip_ddl_history").fetchall())


def run(connection, args):
    files = manifest()
    if args.command == "status":
        pending = check_history(files, read_history(connection))
        print(json.dumps({"pending": pending}, indent=2))
        return 1 if pending else 0
    with connection.transaction():
        connection.execute("SET LOCAL lock_timeout = '5s'")
        connection.execute("SET LOCAL statement_timeout = '5min'")
        connection.execute("SELECT pg_advisory_xact_lock(2152026)")
        connection.execute(HISTORY)
        history = read_history(connection)
        if args.command == "baseline":
            if history:
                raise ValueError("Baseline requires an empty history")
            snapshot = json.loads(Path(args.snapshot).read_text(encoding="utf-8"))
            expected = snapshot["base_schema_sha256"]
            baseline_files = snapshot["base_files"]
            if not baseline_files or any(files.get(name) != value for name,value in baseline_files.items()):
                raise ValueError("Snapshot DDL checksums differ from this checkout")
            actual = digest(connection.execute(SIGNATURE_SQL).fetchone()[0])
            if actual != expected:
                raise ValueError("Database schema differs from the verified baseline snapshot")
            for name, checksum in baseline_files.items():
                connection.execute("INSERT INTO mozip_ddl_history(filename,sha256,method) VALUES (%s,%s,'baseline')",
                    (name, checksum))
            print(f"Recorded {len(baseline_files)} verified existing DDL files")
        else:
            pending = check_history(files, history)
            if not pending or args.file != pending[0]:
                raise ValueError(f"Apply exactly the next pending file: {pending[:1]}")
            sql = (DDL / args.file).read_text(encoding="utf-8")
            connection.execute(sql, prepare=False)
            connection.execute("INSERT INTO mozip_ddl_history(filename,sha256,method) VALUES (%s,%s,'apply')",
                (args.file, files[args.file]))
            print("Applied:", args.file)
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("status")
    apply = sub.add_parser("apply"); apply.add_argument("--file", required=True)
    baseline = sub.add_parser("baseline"); baseline.add_argument("--snapshot", required=True)
    args = parser.parse_args()
    import psycopg
    try:
        # Use PGSERVICE/PGPASSFILE or an explicitly supplied local environment; never print connection details.
        with psycopg.connect(os.environ.get("MOZIP_DDL_DSN", ""), autocommit=True) as connection:
            return run(connection, args)
    except ValueError as error:
        print(str(error)); return 2
    except Exception as error:
        print("DDL operation failed:", type(error).__name__); return 2


if __name__ == "__main__":
    raise SystemExit(main())
