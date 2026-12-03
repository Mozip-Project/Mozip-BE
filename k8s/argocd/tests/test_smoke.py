import importlib.util
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

DIRECTORY = Path(__file__).resolve().parents[2] / "base/verification"
sys.path.insert(0, str(DIRECTORY))
import verify


class SmokeTest(unittest.TestCase):
    @patch.object(verify.http.client, "HTTPSConnection")
    @patch.object(verify.socket, "create_connection")
    @patch.object(verify.ssl, "create_default_context")
    def test_internal_route_keeps_original_tls_hostname(self, context, socket_connection, http_connection):
        response = http_connection.return_value.getresponse.return_value
        response.status = 200
        response.read.return_value = b'{"ok": true}'
        result = verify.json_request("https://api.example.invalid/api/health", connect_host="ingress.internal")
        self.assertEqual(result, {"ok": True})
        socket_connection.assert_called_once_with(("ingress.internal", 443), timeout=10)
        context.return_value.wrap_socket.assert_called_once_with(
            socket_connection.return_value.__enter__.return_value, server_hostname="api.example.invalid")
        http_connection.assert_called_once_with("api.example.invalid", 443, timeout=10, context=context.return_value)

    @patch.object(verify, "json_request")
    def test_semantic_graphql_error_fails_even_with_http_200(self, request):
        request.side_effect = [{"data": {"status": "UP"}}, {"errors": [{"message": "DB unavailable"}]}]
        with self.assertRaises(RuntimeError): verify.smoke("https://example.invalid")

    @patch.object(verify, "json_request")
    def test_authentication_regression_fails(self, request):
        request.side_effect = [{"data": {"status": "UP"}}, {"data": {"postings": {"items": []}}}, {"data": {"me": {"id": "1"}}}]
        with self.assertRaises(RuntimeError): verify.smoke("https://example.invalid")

    @patch.object(verify, "json_request")
    def test_expected_boundary_passes(self, request):
        request.side_effect = [{"data": {"status": "UP"}}, {"data": {"postings": {"items": []}}},
            {"errors": [{"extensions": {"code": "COMMON_401"}}]}]
        verify.smoke("https://example.invalid")
