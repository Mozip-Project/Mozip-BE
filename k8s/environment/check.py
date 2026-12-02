#!/usr/bin/env python3
"""Check environment drift; external writes require an explicit --apply."""

import argparse
import base64
import json
from pathlib import Path
import subprocess
import sys
import urllib.error
import urllib.request


HERE = Path(__file__).resolve().parent
DISCORD_APP_ID = "1577637910457356329"
DISCORD_ENDPOINT = "https://api.mo-zip.com/api/discord/interactions"
TARGETS = {
    "dev": ("mozip-dev", "https://api-dev.mo-zip.com", "mozip-dev-assets"),
    "prod": ("mozip", "https://api.mo-zip.com", "mozip-prod-assets"),
}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise RuntimeError("Unexpected HTTP redirect; credentials were not forwarded")


def http(url, method="GET", headers=None, body=None):
    request = urllib.request.Request(url, data=body, method=method, headers={
        "User-Agent": "MozipEnvironmentCheck/1.0", **(headers or {}),
    })
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=15) as response:
            return response.status, response.headers, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.headers, error.read()
    except urllib.error.URLError:
        raise RuntimeError("HTTP connection failed") from None


def command(*args):
    result = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", timeout=60)
    if result.returncode:
        # External command output may contain Secret data or authentication details.
        raise RuntimeError(f"{args[0]} failed (exit {result.returncode}); inspect access/configuration locally")
    return result.stdout


def kubectl(context, namespace, *args):
    return command("kubectl", "--context", context, "--request-timeout=15s", "-n", namespace, *args)


def backup(path, data):
    # Never replace a previous recovery point.
    with Path(path).open("x", encoding="utf-8") as output:
        json.dump(data, output, ensure_ascii=False, indent=2)
        output.write("\n")


def cors_policy():
    return json.loads((HERE / "s3-cors-prod.json").read_text(encoding="utf-8"))


def check_s3(environment):
    bucket = TARGETS[environment][2]
    problems = []
    for rule in cors_policy()["CORSRules"]:
        for origin in rule["AllowedOrigins"]:
            for method in rule["AllowedMethods"]:
                status, headers, _ = http(
                    f"https://{bucket}.s3.ap-northeast-2.amazonaws.com/environment-check",
                    "OPTIONS", {"Origin": origin, "Access-Control-Request-Method": method,
                                "Access-Control-Request-Headers": "content-type"},
                )
                allowed_methods = {item.strip() for item in headers.get("Access-Control-Allow-Methods", "").split(",")}
                allowed_headers = {item.strip().lower() for item in headers.get("Access-Control-Allow-Headers", "").split(",")}
                if (status != 200 or headers.get("Access-Control-Allow-Origin") != origin
                        or method not in allowed_methods or not ({"*", "content-type"} & allowed_headers)):
                    problems.append(f"S3 {origin} {method}: preflight failed (HTTP {status})")
    return problems


def apply_s3(args):
    if args.environment != "prod":
        raise RuntimeError("This CORS policy is for production only")
    bucket = TARGETS["prod"][2]
    common = ("--bucket", bucket, "--expected-bucket-owner", args.account_id,
              "--region", "ap-northeast-2")
    before = json.loads(command("aws", "s3api", "get-bucket-cors", *common, "--output", "json"))
    backup(args.backup, {"CORSRules": before["CORSRules"]})
    command("aws", "s3api", "put-bucket-cors", *common,
            "--cors-configuration", json.dumps(cors_policy()))
    print("Applied production S3 CORS; verifying browser preflights")


def discord(args):
    namespace = TARGETS[args.environment][0]
    cfg = json.loads(kubectl(args.context, namespace, "get", "configmap", "mozip-config", "-o", "json"))["data"]
    encoded = kubectl(args.context, namespace, "get", "secret", "mozip-secret",
                      "-o", "jsonpath={.data.DISCORD_BOT_TOKEN}")
    token = base64.b64decode(encoded, validate=True).decode().strip()
    if not token:
        raise RuntimeError("Discord bot credential is missing")
    headers = {"Authorization": "Bot " + token, "Content-Type": "application/json"}
    url = "https://discord.com/api/v10/applications/@me"
    status, _, raw = http(url, headers=headers)
    if status != 200:
        raise RuntimeError(f"Discord application lookup failed (HTTP {status})")
    app = json.loads(raw)
    if app.get("id") != DISCORD_APP_ID or app.get("verify_key") != cfg.get("DISCORD_PUBLIC_KEY"):
        raise RuntimeError("Discord application identity/public key does not match the shared review bot")
    if app.get("interactions_endpoint_url") == DISCORD_ENDPOINT:
        return []
    if args.apply:
        if args.environment != "prod":
            raise RuntimeError("Change the shared bot endpoint through the production namespace only")
        backup(args.backup, {"interactions_endpoint_url": app.get("interactions_endpoint_url")})
        status, _, _ = http(url, "PATCH", headers,
                           json.dumps({"interactions_endpoint_url": DISCORD_ENDPOINT}).encode())
        if status != 200:
            raise RuntimeError(f"Discord endpoint update failed (HTTP {status}); check production signature/PING handling")
        status, _, raw = http(url, headers=headers)
        if status == 200 and json.loads(raw).get("interactions_endpoint_url") == DISCORD_ENDPOINT:
            print("Shared Discord review bot now targets production")
            return []
        raise RuntimeError("Discord endpoint verification failed after update")
    return ["Shared Discord interactions endpoint must target " + DISCORD_ENDPOINT]


def check_runtime(args):
    namespace = TARGETS[args.environment][0]
    problems = []
    cfg = json.loads(kubectl(args.context, namespace, "get", "configmap", "mozip-config", "-o", "json"))["data"]
    expected = {"MAIL_PROVIDER": "ses", "DISCORD_ENVIRONMENT": args.environment}
    for key, value in expected.items():
        if cfg.get(key) != value:
            problems.append(f"ConfigMap {key} differs from expected {value}")
    for name in ("mozip-api", "mozip-worker"):
        deployment = json.loads(kubectl(args.context, namespace, "get", "deployment", name, "-o", "json"))
        container = next(c for c in deployment["spec"]["template"]["spec"]["containers"] if c["name"] == name)
        mail = next((e for e in container.get("env", []) if e["name"] == "MAIL_PROVIDER"), {})
        reference = mail.get("valueFrom", {}).get("configMapKeyRef", {})
        if (reference.get("name") != "mozip-config" or reference.get("key") != "MAIL_PROVIDER"
                or reference.get("optional", False)):
            problems.append(f"{name}: MAIL_PROVIDER needs explicit ConfigMap reference")
        pods = json.loads(kubectl(args.context, namespace, "get", "pods", "-l", "app=" + name, "-o", "json"))["items"]
        active = [p for p in pods if not p["metadata"].get("deletionTimestamp")]
        if not active:
            problems.append(f"{name}: no active pods")
        for pod in active:
            pod_name = pod["metadata"]["name"]
            ready = any(c.get("type") == "Ready" and c.get("status") == "True" for c in pod.get("status", {}).get("conditions", []))
            if not ready:
                problems.append(f"{pod_name}: pod not ready")
                continue
            raw = kubectl(args.context, namespace, "exec", pod_name, "-c", name, "--", "env")
            env = dict(line.split("=", 1) for line in raw.splitlines() if "=" in line)
            for key, value in expected.items():
                if env.get(key) != value:
                    problems.append(f"{pod_name}: {key} differs from expected {value}")
            if args.environment == "prod" and env.get("AUTH_BYPASS_ENABLED", "false").lower() != "false":
                problems.append(f"{pod_name}: production authentication bypass must be disabled")
    return problems


def check_auth(environment):
    problems = []
    _, api, _ = TARGETS[environment]
    cases = [("invalid-cookie", {"Cookie": "access_token=invalid-environment-check"}, "AUTH_003")]
    if environment == "dev":
        cases.append(("no-mock", {"X-Mock-Role": "NONE"}, "COMMON_401"))
    else:
        cases.append(("anonymous", {}, "COMMON_401"))
    for name, headers, expected in cases:
        status, _, raw = http(api + "/graphql", "POST", {"Content-Type": "application/json", **headers},
                              b'{"query":"query EnvironmentCheck { me { id } }"}')
        try:
            response = json.loads(raw)
        except (ValueError, UnicodeError):
            response = {}
        errors = [e.get("extensions", {}).get("code") for e in response.get("errors", [])]
        if status != 200 or expected not in errors or (response.get("data") or {}).get("me") is not None:
            problems.append(f"Authentication {name}: expected GraphQL {expected} without user data")
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "s3", "discord", "auth"))
    parser.add_argument("--environment", choices=tuple(TARGETS), default="prod")
    parser.add_argument("--context", help="Explicit kubectl context for runtime/Discord checks")
    parser.add_argument("--apply", action="store_true", help="Apply external configuration (s3/discord only)")
    parser.add_argument("--backup", help="New file for the previous external configuration")
    parser.add_argument("--account-id", help="Expected 12-digit AWS bucket owner for S3 writes")
    args = parser.parse_args(argv)
    if args.action in ("check", "discord") and not args.context:
        parser.error("--context is required")
    if args.apply and (args.action not in ("s3", "discord") or args.environment != "prod" or not args.backup):
        parser.error("--apply requires s3/discord, --environment prod and --backup")
    if args.apply and args.action == "s3" and (not args.account_id or len(args.account_id) != 12 or not args.account_id.isdigit()):
        parser.error("S3 --apply requires a 12-digit --account-id")
    problems = []
    checks = []
    if args.action in ("s3", "check"):
        if args.apply:
            apply_s3(args)
        checks.append(("S3", lambda: check_s3(args.environment)))
    if args.action in ("discord", "check"):
        checks.append(("Discord", lambda: discord(args)))
    if args.action == "check":
        checks.append(("Runtime", lambda: check_runtime(args)))
    if args.action in ("auth", "check"):
        checks.append(("Authentication", lambda: check_auth(args.environment)))
    for label, check in checks:
        try:
            found = check()
            problems.extend(found)
            print(f"{label}: {'FAIL' if found else 'PASS'}")
        except (RuntimeError, OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
            detail = str(error) if isinstance(error, RuntimeError) else type(error).__name__
            problems.append(f"{label}: {detail}")
    for problem in problems:
        print("FAIL: " + problem)
    if args.action == "check":
        print("Database constraints require the separate db/checks/application_position_unique.sql check")
    return 1 if problems else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (RuntimeError, OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        detail = str(error) if isinstance(error, RuntimeError) else type(error).__name__
        print(f"FAIL: {detail}; configuration may need rechecking", file=sys.stderr)
        sys.exit(1)
