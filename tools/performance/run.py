"""Run isolated, sequential k6 measurements and sample application metrics."""
import argparse
import json
from pathlib import Path
import subprocess
import threading
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
RESULTS = ROOT / "tools/performance/results"


def sample_metrics(stop, output):
    with output.open("w", encoding="utf-8") as target:
        while not stop.is_set():
            try:
                with urllib.request.urlopen("http://127.0.0.1:19090/actuator/prometheus", timeout=3) as response:
                    text = response.read().decode()
                selected = [line for line in text.splitlines() if line.startswith((
                    "process_cpu_usage", "process_resident_memory_bytes", "jvm_memory_used_bytes",
                    "hikaricp_connections", "jvm_threads_live_threads"))]
                target.write(json.dumps({"timestamp": time.time(), "metrics": selected}) + "\n")
                target.flush()
            except Exception as error:
                target.write(json.dumps({"timestamp": time.time(), "error": type(error).__name__}) + "\n")
            stop.wait(2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--duration", default="30s")
    parser.add_argument("--vus", type=int, nargs="+", default=[1, 10, 30])
    args = parser.parse_args()
    if any(v < 1 or v > 100 for v in args.vus):
        parser.error("VUs must be 1..100")
    failures = []
    for scenario in ("search", "save", "evaluation"):
        for vus in args.vus:
            name = f"{scenario}-{vus}vu"
            stop = threading.Event()
            sampler = threading.Thread(target=sample_metrics, args=(stop, RESULTS / f"{name}-metrics.jsonl"))
            sampler.start()
            try:
                result = subprocess.run(["k6", "run", "--quiet", "-e", f"SCENARIO={scenario}",
                    "-e", f"VUS={vus}", "-e", f"DURATION={args.duration}", "-e",
                    f"SUMMARY=tools/performance/results/{name}.json", "tools/performance/load.js"], cwd=ROOT)
                if result.returncode: failures.append(name)
                data = json.loads((RESULTS / f"{name}.json").read_text())
                print(name, json.dumps({"requests": data["metrics"]["http_reqs"]["values"],
                    "latency": data["metrics"]["operation_duration"]["values"],
                    "errors": data["metrics"]["operation_errors"]["values"]}), flush=True)
            finally:
                stop.set(); sampler.join()
    return bool(failures)


if __name__ == "__main__":
    raise SystemExit(main())
