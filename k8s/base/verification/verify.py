"""Read-only deployment and HTTPS GraphQL smoke gate for ArgoCD Sync hooks."""
import json
import http.client
import os
from pathlib import Path
import ssl
import socket
import time
import urllib.request
import urllib.parse

from rollout import deployment_problems


def json_request(url, payload=None, headers=None, context=None, connect_host=None):
    body = None if payload is None else json.dumps(payload).encode()
    headers = {"Content-Type": "application/json", **(headers or {})}
    if connect_host:
        parsed = urllib.parse.urlsplit(url)
        if parsed.scheme != "https" or not parsed.hostname:
            raise ValueError("Ingress routing requires HTTPS")
        tls = context or ssl.create_default_context()
        connection = http.client.HTTPSConnection(parsed.hostname, parsed.port or 443, timeout=10, context=tls)
        # The cluster cannot hairpin through its public IP. Keep the original Host/SNI and certificate validation.
        with socket.create_connection((connect_host, parsed.port or 443), timeout=10) as transport:
            try:
                connection.sock = tls.wrap_socket(transport, server_hostname=parsed.hostname)
                path = parsed.path or "/"
                if parsed.query: path += "?" + parsed.query
                connection.request("GET" if body is None else "POST", path, body=body, headers=headers)
                response = connection.getresponse()
                if response.status != 200:
                    raise RuntimeError(f"Unexpected HTTP status: {response.status}")
                return json.loads(response.read())
            finally:
                connection.close()
    request = urllib.request.Request(url, data=body,
        headers=headers)
    with urllib.request.urlopen(request, timeout=10, context=context) as response:
        if response.status != 200:
            raise RuntimeError(f"Unexpected HTTP status: {response.status}")
        return json.load(response)


def smoke(base_url, require_auth=True, connect_host=None):
    health = json_request(base_url + "/api/health", connect_host=connect_host)
    if health.get("data", {}).get("status") != "UP":
        raise RuntimeError("Application health response failed")
    result = json_request(base_url + "/graphql", {"query": "{ postings(size:1) { items { id title } } }"}, connect_host=connect_host)
    if result.get("errors") or not isinstance(result.get("data", {}).get("postings", {}).get("items"), list):
        raise RuntimeError("Public posting query failed")
    if not require_auth:
        return
    result = json_request(base_url + "/graphql", {"query": "{ me { id } }"}, connect_host=connect_host)
    codes = {error.get("extensions", {}).get("code") for error in result.get("errors", [])}
    if "COMMON_401" not in codes:
        raise RuntimeError("Anonymous authentication boundary failed")


def main():
    service_account = Path("/var/run/secrets/kubernetes.io/serviceaccount")
    namespace = service_account.joinpath("namespace").read_text().strip()
    token = service_account.joinpath("token").read_text().strip()
    context = ssl.create_default_context(cafile=str(service_account / "ca.crt"))
    host = os.environ["KUBERNETES_SERVICE_HOST"]
    base = f"https://{host}:{os.environ.get('KUBERNETES_SERVICE_PORT_HTTPS', '443')}"
    deadline = time.monotonic() + 480
    while True:
        try:
            for name, variable in (("mozip-api", "API_IMAGE"), ("mozip-worker", "WORKER_IMAGE")):
                actual = json_request(f"{base}/apis/apps/v1/namespaces/{namespace}/deployments/{name}",
                    headers={"Authorization": "Bearer " + token}, context=context)
                expected = {"metadata": {"name": name}, "spec": {"template": {"spec": {"containers": [
                    {"name": name, "image": os.environ[variable]}]}}}}
                problems = deployment_problems(expected, actual)
                if problems:
                    raise RuntimeError("; ".join(problems))
            # Development explicitly enables auth bypass; production must enforce anonymous denial.
            smoke("https://" + os.environ["INGRESS_HOST"], require_auth=namespace == "mozip",
                connect_host=os.environ.get("INGRESS_CONNECT_HOST"))
            print("PASS: expected API/worker images fully rolled out; HTTPS and GraphQL smoke succeeded", flush=True)
            return
        except Exception as error:
            print("Waiting for deployment verification:", type(error).__name__, str(error), flush=True)
            if time.monotonic() >= deadline:
                raise RuntimeError("Deployment verification failed; inspect hook logs and recovery runbook") from error
            time.sleep(5)


if __name__ == "__main__":
    main()
