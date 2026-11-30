#!/usr/bin/env python3
"""Check production deployment; --apply bootstraps the existing root Application."""

import argparse
import json
from pathlib import Path
import subprocess
import sys
import time


REPO = Path(__file__).resolve().parents[2]
APPLICATION_FILES = ("root.yaml", "application-prod.yaml", "application-dev.yaml")
DEPLOYMENTS = ("mozip-api", "mozip-worker")


def json_objects(output):
    # kubectl emits separate JSON documents when several manifests are supplied.
    decoder = json.JSONDecoder()
    objects = []
    remaining = output.strip()
    while remaining:
        item, end = decoder.raw_decode(remaining)
        objects.extend(item["items"] if item.get("kind") == "List" else [item])
        remaining = remaining[end:].strip()
    return objects


class Kubectl:
    def __init__(self, context):
        self.context = context

    def run(self, *args, stdin=None):
        command = ["kubectl", "--context", self.context, "--request-timeout=15s", *args]
        result = subprocess.run(
            command, input=stdin, capture_output=True, text=True, encoding="utf-8", timeout=60
        )
        if result.returncode:
            raise RuntimeError(result.stderr.strip() or "kubectl failed")
        return result.stdout

    def manifests(self, *args, stdin=None):
        return json_objects(self.run(
            "create", "--dry-run=client", "--validate=false", *args, "-o", "json", stdin=stdin
        ))

    def get(self, resource, namespace):
        return json.loads(self.run("get", resource, "-n", namespace, "-o", "json"))["items"]


def expected_state(kubectl):
    applications = []
    for filename in APPLICATION_FILES:
        applications.extend(kubectl.manifests("-f", str(REPO / "k8s/argocd" / filename)))
    rendered = kubectl.run("kustomize", str(REPO / "k8s/overlays/prod"))
    deployments = {
        item["metadata"]["name"]: item
        for item in kubectl.manifests("-f", "-", stdin=rendered)
        if item["kind"] == "Deployment"
    }
    if set(deployments) != set(DEPLOYMENTS):
        raise RuntimeError("Prod overlay must contain both mozip-api and mozip-worker deployments")
    return applications, deployments


def application_problems(expected, actual):
    name = expected["metadata"]["name"]
    prefix = f"Application/{name}"
    if actual is None:
        return [f"{prefix}: missing"]
    problems = []
    spec = actual.get("spec", {})
    desired = expected["spec"]
    for field in ("source", "destination", "syncPolicy"):
        if spec.get(field) != desired.get(field):
            problems.append(f"{prefix}: {field} differs from repository ({spec.get(field)})")
    status = actual.get("status", {})
    sync = status.get("sync", {})
    if sync.get("status") != "Synced":
        problems.append(f"{prefix}: sync={sync.get('status', 'Unknown')}")
    # A just-patched spec can still have a stale Synced status from the old source.
    compared = sync.get("comparedTo", {})
    for field in ("source", "destination"):
        if compared.get(field) != desired.get(field):
            problems.append(f"{prefix}: controller has not compared the expected {field}")
    for condition in status.get("conditions", []):
        if condition.get("type", "").endswith("Error"):
            problems.append(f"{prefix}: {condition['type']}: {condition.get('message', '')}")
    phase = status.get("operationState", {}).get("phase")
    if phase in ("Running", "Terminating", "Failed", "Error"):
        problems.append(f"{prefix}: operation={phase}")
    return problems


def images(deployment):
    return {
        container["name"]: container["image"]
        for container in deployment["spec"]["template"]["spec"]["containers"]
    }


def deployment_problems(expected, actual):
    prefix = f"Deployment/{expected['metadata']['name']}"
    if actual is None:
        return [f"{prefix}: missing"]
    problems = []
    if images(actual) != images(expected):
        problems.append(f"{prefix}: images={images(actual)}; expected={images(expected)}")
    status = actual.get("status", {})
    desired = actual["spec"].get("replicas", 1)
    if desired < 1:
        problems.append(f"{prefix}: scaled to zero")
    if status.get("observedGeneration", 0) < actual["metadata"].get("generation", 1):
        problems.append(f"{prefix}: controller has not observed the current generation")
    for field in ("replicas", "updatedReplicas", "readyReplicas", "availableReplicas"):
        if status.get(field, 0) != desired:
            problems.append(f"{prefix}: {field}={status.get(field, 0)}; expected={desired}")
    for condition in status.get("conditions", []):
        if condition.get("type") == "Progressing" and condition.get("status") == "False":
            problems.append(f"{prefix}: {condition.get('reason', 'rollout failed')}")
    return problems


def inspect(kubectl, applications, deployments):
    actual_apps = {a["metadata"]["name"]: a for a in kubectl.get("applications.argoproj.io", "argocd")}
    actual_deployments = {d["metadata"]["name"]: d for d in kubectl.get("deployments", "mozip")}
    problems = []
    for application in applications:
        problems.extend(application_problems(application, actual_apps.get(application["metadata"]["name"])))
    for name, deployment in deployments.items():
        problems.extend(deployment_problems(deployment, actual_deployments.get(name)))
    return problems


def recover(kubectl, apply=False, timeout=600):
    applications, deployments = expected_state(kubectl)
    print(f"Context: {kubectl.context}; production namespace: mozip", flush=True)
    for name, deployment in deployments.items():
        print(f"Expected {name}: {images(deployment)}", flush=True)
    if apply:
        # Root reconciles the existing child Applications; never delete/recreate them.
        print("Applying root Application; this enables automatic prod/dev reconciliation.", flush=True)
        kubectl.run("apply", "-f", str(REPO / "k8s/argocd/root.yaml"))
    deadline = time.monotonic() + (timeout if apply else 0)
    previous = None
    while True:
        problems = inspect(kubectl, applications, deployments)
        if not problems:
            print("PASS: Applications synced; production API and worker rolled out at expected images.")
            print("Next: check https://api.mo-zip.com/api/health and the required user flows.")
            return 0
        if problems != previous:
            for problem in problems:
                print(f"FAIL: {problem}", flush=True)
            previous = problems
        if time.monotonic() >= deadline:
            print("Deployment is not verified. See k8s/argocd/README.md; no automatic rollback was attempted.")
            return 1
        time.sleep(min(10, max(0, deadline - time.monotonic())))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--context", required=True, help="Explicit kubectl context to inspect or recover")
    parser.add_argument("--apply", action="store_true", help="Apply root and wait; first complete DB/Secret preparation in README")
    parser.add_argument("--timeout", type=int, default=600, help="Seconds to wait after --apply (default: 600)")
    args = parser.parse_args()
    if args.timeout < 1:
        parser.error("--timeout must be positive")
    try:
        return recover(Kubectl(args.context), args.apply, args.timeout)
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
