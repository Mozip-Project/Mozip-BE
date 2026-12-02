"""Measure the posting search query before/after a trigram index in the isolated fixture only."""
import argparse
import json
from pathlib import Path
import statistics
import subprocess

import psycopg


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--container", required=True)
    args = parser.parse_args()
    info = json.loads(subprocess.check_output(["docker", "inspect", args.container], text=True))[0]
    if info["Config"]["Labels"].get("org.testcontainers") != "true":
        raise ValueError("Only the disposable Testcontainers database is allowed")
    port = info["NetworkSettings"]["Ports"]["5432/tcp"][0]["HostPort"]
    query = """SELECT p.* FROM postings p WHERE p.status='RECRUITING' AND p.title LIKE '%KUSITMS%'
        ORDER BY p.bumped_at DESC, p.id DESC OFFSET 0 ROWS FETCH FIRST 20 ROWS ONLY"""
    count_query = "SELECT count(*) FROM postings WHERE status='RECRUITING' AND title LIKE '%KUSITMS%'"
    with psycopg.connect(host="127.0.0.1", port=port, user="test", password="test", dbname="test") as connection:
        rows = connection.execute("SELECT count(*) FROM postings").fetchone()[0]
        if rows != 3002:
            raise ValueError("Expected the dedicated 3002-row performance fixture")
        connection.execute("DROP INDEX IF EXISTS idx_postings_title_trgm")
        connection.execute("ANALYZE postings")
        def measure(sql):
            plans = [connection.execute("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + sql).fetchone()[0][0]
                     for _ in range(11)]
            return {"warmup":plans[0], "runs":plans[1:],
                    "median_execution_ms":statistics.median(p["Execution Time"] for p in plans[1:])}
        before = {"list":measure(query), "count":measure(count_query)}
        connection.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm")
        connection.execute("CREATE INDEX idx_postings_title_trgm ON postings USING gin (title gin_trgm_ops)")
        connection.execute("ANALYZE postings")
        after = {"list":measure(query), "count":measure(count_query)}
        index_bytes = connection.execute("SELECT pg_relation_size('idx_postings_title_trgm')").fetchone()[0]
        result = {"rows":rows,"query":query,"count_query":count_query,"before":before,"after":after,
                  "index_bytes":index_bytes,"note":"Same connection and data; 1 warmup + 10 measured runs; index rolled back"}
        connection.rollback()
    output = Path(__file__).resolve().parent / "results/explain.json"
    output.write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
    print(json.dumps({"before_ms":{k:v["median_execution_ms"] for k,v in before.items()},
        "after_ms":{k:v["median_execution_ms"] for k,v in after.items()},"index_bytes":index_bytes}))


if __name__ == "__main__": main()
