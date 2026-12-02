import argparse
import base64
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("environment_check", Path(__file__).resolve().parents[1] / "check.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)


def args(**kwargs):
    return argparse.Namespace(environment="prod", context="test-context", apply=False, backup=None,
                              account_id="123456789012", **kwargs)


class EnvironmentCheckTest(unittest.TestCase):
    def test_s3_checks_both_real_origins_and_all_required_methods(self):
        def response(url, method, headers):
            self.assertEqual(method, "OPTIONS")
            self.assertIn("mozip-prod-assets.s3", url)
            return 200, {"Access-Control-Allow-Origin": headers["Origin"],
                         "Access-Control-Allow-Methods": "PUT, GET, HEAD",
                         "Access-Control-Allow-Headers": "content-type"}, b""
        with patch.object(check, "http", side_effect=response) as request:
            self.assertEqual(check.check_s3("prod"), [])
        self.assertEqual(request.call_count, 6)

    def test_http_200_without_cors_permissions_still_fails(self):
        with patch.object(check, "http", return_value=(200, {}, b"")):
            self.assertEqual(len(check.check_s3("prod")), 6)

    def test_prod_cors_policy_does_not_allow_localhost(self):
        origins = check.cors_policy()["CORSRules"][0]["AllowedOrigins"]
        self.assertEqual(set(origins), {"https://www.mo-zip.com", "https://mo-zip.com"})

    def test_graphql_null_data_and_expected_errors_pass(self):
        def response(url, method, headers, body):
            code = "AUTH_003" if "Cookie" in headers else "COMMON_401"
            return 200, {}, json.dumps({"data": None, "errors": [{"extensions": {"code": code}}]}).encode()
        with patch.object(check, "http", side_effect=response):
            self.assertEqual(check.check_auth("prod"), [])
            self.assertEqual(check.check_auth("dev"), [])

    def test_mocked_user_is_detected_even_when_http_is_200(self):
        with patch.object(check, "http", return_value=(200, {}, b'{"data":{"me":{"id":"1"}}}')):
            self.assertEqual(len(check.check_auth("dev")), 2)

    def test_partial_user_data_cannot_pass_with_an_auth_error(self):
        raw = b'{"data":{"me":{"id":"1"}},"errors":[{"extensions":{"code":"AUTH_003"}}]}'
        with patch.object(check, "http", return_value=(200, {}, raw)):
            self.assertEqual(len(check.check_auth("prod")), 2)

    def discord_kubectl(self, context, namespace, *command):
        if "configmap" in command:
            return json.dumps({"data": {"DISCORD_PUBLIC_KEY": "public-key"}})
        return base64.b64encode(b"test-bot-token").decode()

    def application(self, endpoint="https://api-dev.mo-zip.com/api/discord/interactions", app_id=None):
        return 200, {}, json.dumps({"id": app_id or check.DISCORD_APP_ID, "verify_key": "public-key",
                                   "interactions_endpoint_url": endpoint}).encode()

    def test_discord_check_is_read_only_and_reports_wrong_endpoint(self):
        with patch.object(check, "kubectl", side_effect=self.discord_kubectl), \
                patch.object(check, "http", return_value=self.application()) as request, \
                patch.object(check, "backup") as backup:
            self.assertEqual(len(check.discord(args())), 1)
            self.assertEqual(request.call_count, 1)
            self.assertNotIn("PATCH", request.call_args.args)
            backup.assert_not_called()

    def test_discord_wrong_app_identity_blocks_apply(self):
        options = args()
        options.apply = True
        with patch.object(check, "kubectl", side_effect=self.discord_kubectl), \
                patch.object(check, "http", return_value=self.application(app_id="another-app")), \
                patch.object(check, "backup") as backup:
            with self.assertRaisesRegex(RuntimeError, "identity"):
                check.discord(options)
            backup.assert_not_called()

    def test_discord_apply_backs_up_only_endpoint_then_verifies(self):
        options = args()
        options.apply = True
        with tempfile.TemporaryDirectory() as directory:
            options.backup = str(Path(directory) / "discord.json")
            responses = [self.application(), self.application(check.DISCORD_ENDPOINT), self.application(check.DISCORD_ENDPOINT)]
            with patch.object(check, "kubectl", side_effect=self.discord_kubectl), \
                    patch.object(check, "http", side_effect=responses) as request, contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(check.discord(options), [])
            saved = json.loads(Path(options.backup).read_text())
            self.assertEqual(list(saved), ["interactions_endpoint_url"])
            update = request.call_args_list[1].args
            self.assertEqual(update[1], "PATCH")
            self.assertEqual(json.loads(update[3]), {"interactions_endpoint_url": check.DISCORD_ENDPOINT})

    def test_existing_backup_prevents_external_write(self):
        options = args()
        options.apply = True
        with tempfile.TemporaryDirectory() as directory:
            options.backup = str(Path(directory) / "discord.json")
            Path(options.backup).write_text("original")
            with patch.object(check, "kubectl", side_effect=self.discord_kubectl), \
                    patch.object(check, "http", return_value=self.application()) as request:
                with self.assertRaises(FileExistsError):
                    check.discord(options)
                self.assertEqual(request.call_count, 1)
            self.assertEqual(Path(options.backup).read_text(), "original")

    def test_s3_apply_preserves_old_rules_before_put_and_checks_owner(self):
        options = args()
        old = {"CORSRules": [{"AllowedOrigins": ["http://localhost:3000"]}], "ResponseMetadata": {}}
        with tempfile.TemporaryDirectory() as directory:
            options.backup = str(Path(directory) / "s3.json")
            def command(*command):
                self.assertIn("--expected-bucket-owner", command)
                self.assertIn(options.account_id, command)
                if "get-bucket-cors" in command:
                    return json.dumps(old)
                self.assertEqual(json.loads(Path(options.backup).read_text()), {"CORSRules": old["CORSRules"]})
                self.assertIn("put-bucket-cors", command)
                return ""
            with patch.object(check, "command", side_effect=command), contextlib.redirect_stdout(io.StringIO()):
                check.apply_s3(options)

    def test_check_cannot_mutate_and_dev_cannot_change_shared_bot(self):
        for command in (["check", "--context", "test", "--apply", "--backup", "x"],
                        ["discord", "--context", "test", "--environment", "dev", "--apply", "--backup", "x"],
                        ["s3", "--apply", "--backup", "x"]):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as result:
                check.main(command)
            self.assertEqual(result.exception.code, 2)

    def test_check_continues_after_failure_and_exits_nonzero(self):
        with patch.object(check, "check_s3", side_effect=RuntimeError("connection failed")), \
                patch.object(check, "discord", return_value=[]), \
                patch.object(check, "check_runtime", return_value=[]), \
                patch.object(check, "check_auth", return_value=[]) as auth, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check.main(["check", "--context", "test"]), 1)
            auth.assert_called_once()

    def test_subprocess_stderr_does_not_leak_secret(self):
        result = argparse.Namespace(returncode=1, stderr="sensitive-value", stdout="sensitive-value")
        with patch.object(check.subprocess, "run", return_value=result):
            with self.assertRaises(RuntimeError) as error:
                check.command("kubectl", "get", "secret")
        self.assertNotIn("sensitive-value", str(error.exception))

    def test_auth_check_can_run_outside_cluster_without_context(self):
        with patch.object(check, "check_auth", return_value=[]) as auth, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(check.main(["auth", "--environment", "prod"]), 0)
            auth.assert_called_once_with("prod")

    def test_runtime_detects_stale_replica_even_if_other_replica_is_correct(self):
        def kubectl(context, namespace, *command):
            if command[:2] == ("get", "configmap"):
                return json.dumps({"data": {"MAIL_PROVIDER": "ses", "DISCORD_ENVIRONMENT": "prod"}})
            if command[:2] == ("get", "deployment"):
                container = {"name": command[2], "env": [{"name": "MAIL_PROVIDER", "valueFrom": {
                    "configMapKeyRef": {"name": "mozip-config", "key": "MAIL_PROVIDER", "optional": False}}}]}
                return json.dumps({"spec": {"template": {"spec": {"containers": [container]}}}})
            if command[:2] == ("get", "pods"):
                app = command[3].split("=")[1]
                return json.dumps({"items": [{"metadata": {"name": app + suffix}, "status": {
                    "conditions": [{"type": "Ready", "status": "True"}]}} for suffix in ("-new", "-old")]})
            provider = "logging" if command[1] == "mozip-worker-old" else "ses"
            return f"MAIL_PROVIDER={provider}\nDISCORD_ENVIRONMENT=prod\nAUTH_BYPASS_ENABLED=false\n"
        with patch.object(check, "kubectl", side_effect=kubectl):
            self.assertEqual(check.check_runtime(args()), ["mozip-worker-old: MAIL_PROVIDER differs from expected ses"])


if __name__ == "__main__":
    unittest.main()
