import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest
import uuid
from unittest.mock import patch

import psycopg
import manage
from schema import SIGNATURE_SQL, digest


class ManualDdlIntegrationTest(unittest.TestCase):
    def test_verified_baseline_drift_and_atomic_failure(self):
        name = "mozip-ddl-ledger-" + uuid.uuid4().hex[:12]
        root = Path(__file__).resolve().parents[2]
        def docker(*args):
            return subprocess.check_output(["docker", *args], text=True, encoding="utf-8")
        try:
            docker("run", "--rm", "-d", "--name", name, "-p", "127.0.0.1::5432", "-e",
                "POSTGRES_HOST_AUTH_METHOD=trust", "pgvector/pgvector:pg17")
            for _ in range(60):
                if subprocess.run(["docker","exec",name,"pg_isready","-U","postgres"],capture_output=True).returncode == 0:
                    break
                time.sleep(1)
            else: self.fail("PostgreSQL startup timeout")
            info = json.loads(docker("inspect", name))[0]
            port = info["NetworkSettings"]["Ports"]["5432/tcp"][0]["HostPort"]
            with psycopg.connect(host="127.0.0.1",port=port,user="postgres",dbname="postgres",autocommit=True) as db:
                for path in sorted(manage.DDL.glob("*.sql")):
                    db.execute(path.read_text(encoding="utf-8"),prepare=False)
                with tempfile.TemporaryDirectory(prefix="ddl-ledger-") as directory:
                    directory = Path(directory)
                    snapshot = directory / "snapshot.json"
                    files = manage.manifest()
                    snapshot.write_text(json.dumps({"base_files":files,
                        "base_schema_sha256":digest(db.execute(SIGNATURE_SQL).fetchone()[0])}),encoding="utf-8")
                    baseline = argparse.Namespace(command="baseline",snapshot=str(snapshot))
                    db.execute("CREATE TABLE unexpected_schema(id int)")
                    with self.assertRaises(ValueError): manage.run(db,baseline)
                    db.execute("DROP TABLE unexpected_schema")
                    self.assertEqual(0,manage.run(db,baseline))
                    self.assertEqual(0,manage.run(db,argparse.Namespace(command="status")))
                    first = next(iter(files))
                    db.execute("UPDATE mozip_ddl_history SET sha256=%s WHERE filename=%s",("0"*64,first))
                    with self.assertRaises(ValueError): manage.run(db,argparse.Namespace(command="status"))
                    db.execute("UPDATE mozip_ddl_history SET sha256=%s WHERE filename=%s",(files[first],first))
                    fixture = directory / "ddl"; shutil.copytree(manage.DDL,fixture)
                    (fixture / "999_failure.sql").write_text("CREATE TABLE must_rollback(id int); SELECT 1/0;",encoding="utf-8")
                    with patch.object(manage,"DDL",fixture), self.assertRaises(psycopg.errors.DivisionByZero):
                        manage.run(db,argparse.Namespace(command="apply",file="999_failure.sql"))
                    self.assertIsNone(db.execute("SELECT to_regclass('public.must_rollback')").fetchone()[0])
                    self.assertEqual(0,db.execute("SELECT count(*) FROM mozip_ddl_history WHERE filename='999_failure.sql'").fetchone()[0])
        finally:
            subprocess.run(["docker","rm","-f",name],capture_output=True)
