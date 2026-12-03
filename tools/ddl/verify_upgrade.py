"""Verify immutable DDL and fresh vs upgrade schemas in an isolated Docker PostgreSQL."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time
import uuid

from schema import SIGNATURE_SQL, digest

ROOT = Path(__file__).resolve().parents[2]


def run(*args, stdin=None):
    result = subprocess.run(args, input=stdin, capture_output=True, text=True, encoding="utf-8", cwd=ROOT)
    if result.returncode:
        raise RuntimeError(result.stderr.strip())
    return result.stdout


def verify(base_ref, report):
    names = run("git", "ls-tree", "-r", "--name-only", base_ref, "--", "db/ddl").splitlines()
    old = {Path(name).name: run("git", "show", f"{base_ref}:{name}") for name in names if name.endswith(".sql")}
    current = {p.name: p.read_text(encoding="utf-8") for p in sorted((ROOT / "db/ddl").glob("*.sql"))}
    for name, content in old.items():
        if current.get(name) != content:
            raise ValueError(f"Existing DDL changed or removed: {name}")
    pending = [name for name in current if name not in old]
    if old and pending and min(pending) < max(old):
        raise ValueError("New DDL must follow the existing filename order")
    container = "mozip-ddl-check-" + uuid.uuid4().hex[:12]
    try:
        run("docker", "run", "--rm", "-d", "--name", container, "-e", "POSTGRES_HOST_AUTH_METHOD=trust",
            "pgvector/pgvector:pg17")
        for _ in range(60):
            ready = subprocess.run(["docker","exec",container,"pg_isready","-U","postgres"],
                capture_output=True).returncode == 0
            if ready: break
            time.sleep(1)
        else: raise RuntimeError("Isolated PostgreSQL did not start")
        def sql(database, content):
            return run("docker","exec","-i",container,"psql","-X","-qAt","-v","ON_ERROR_STOP=1",
                "-U","postgres","-d",database,stdin=content)
        sql("postgres","CREATE DATABASE fresh; CREATE DATABASE upgraded;")
        for content in old.values(): sql("upgraded",content)
        base_schema = json.loads(sql("upgraded",SIGNATURE_SQL))
        for name in pending: sql("upgraded",current[name])
        for content in current.values(): sql("fresh",content)
        fresh = json.loads(sql("fresh",SIGNATURE_SQL)); upgraded = json.loads(sql("upgraded",SIGNATURE_SQL))
        if fresh != upgraded: raise ValueError("Fresh schema differs from upgraded schema")
        result = {"base_ref":base_ref,"base_commit":run("git","rev-parse",base_ref).strip(),
            "base_files":{name:hashlib.sha256(content.encode()).hexdigest() for name,content in old.items()},
            "base_schema_sha256":digest(base_schema),"current_schema_sha256":digest(fresh),
            "new_files":pending,"result":"PASS"}
        report.parent.mkdir(parents=True,exist_ok=True)
        report.write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
        print(f"PASS: {len(old)} existing files immutable; {len(pending)} upgrade files; fresh = upgraded")
    finally:
        subprocess.run(["docker","rm","-f",container],capture_output=True)


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-ref",required=True)
    parser.add_argument("--report",type=Path,default=ROOT/"build/ddl-upgrade.json")
    args=parser.parse_args()
    verify(args.base_ref,args.report)
