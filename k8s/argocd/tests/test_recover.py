import copy
import importlib.util
import io
from pathlib import Path
import unittest
from unittest.mock import patch


SPEC = importlib.util.spec_from_file_location("recover", Path(__file__).resolve().parents[1] / "recover.py")
recover = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(recover)


def application(name, path):
    return {
        "metadata": {"name": name},
        "spec": {
            "source": {"repoURL": "https://github.com/Mozip-Project/Mozip-BE.git", "targetRevision": "develop", "path": path},
            "destination": {"namespace": "argocd" if name == "root" else name, "server": "https://kubernetes.default.svc"},
            "syncPolicy": {"automated": {"prune": name != "root", "selfHeal": True}},
        },
    }


def synced(expected):
    result = copy.deepcopy(expected)
    result["status"] = {
        "sync": {"status": "Synced", "comparedTo": copy.deepcopy(expected["spec"])},
        "operationState": {"phase": "Succeeded"},
    }
    return result


def deployment(name, image="expected-sha"):
    return {
        "metadata": {"name": name, "generation": 2},
        "spec": {"replicas": 1, "template": {"spec": {"containers": [{"name": name, "image": image}]}}},
        "status": {"observedGeneration": 2, "replicas": 1, "updatedReplicas": 1, "readyReplicas": 1, "availableReplicas": 1},
    }


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        self.apps = [application("root", "k8s/argocd"), application("mozip", "k8s/overlays/prod"), application("mozip-dev", "k8s/overlays/dev")]
        self.deployments = {name: deployment(name) for name in recover.DEPLOYMENTS}

    def test_original_incident_is_rejected_even_when_old_api_is_ready(self):
        prod = synced(self.apps[1])
        prod["spec"]["source"]["path"] = "k8s/app"
        prod["status"]["sync"]["status"] = "Unknown"
        prod["status"]["conditions"] = [{"type": "ComparisonError", "message": "k8s/app: app path does not exist"}]
        client = FakeKubectl([prod, synced(self.apps[2])], [deployment("mozip-api", "old-sha")])
        problems = "\n".join(recover.inspect(client, self.apps, self.deployments))
        for expected in ["Application/root: missing", "k8s/app", "ComparisonError", "old-sha", "Deployment/mozip-worker: missing"]:
            self.assertIn(expected, problems)

    def test_expected_images_and_complete_rollout_pass(self):
        client = FakeKubectl([synced(a) for a in self.apps], list(self.deployments.values()))
        self.assertEqual([], recover.inspect(client, self.apps, self.deployments))

    def test_app_with_patched_spec_and_stale_sync_status_fails(self):
        actual = synced(self.apps[1])
        actual["status"]["sync"]["comparedTo"]["source"]["path"] = "k8s/app"
        self.assertTrue(recover.application_problems(self.apps[1], actual))

    def test_disabled_automatic_sync_fails(self):
        actual = synced(self.apps[1])
        actual["spec"]["syncPolicy"] = {}
        self.assertTrue(recover.application_problems(self.apps[1], actual))

    def test_failed_or_running_sync_cannot_pass(self):
        for phase in ["Failed", "Error", "Running", "Terminating"]:
            with self.subTest(phase=phase):
                actual = synced(self.apps[1])
                actual["status"]["operationState"]["phase"] = phase
                self.assertTrue(recover.application_problems(self.apps[1], actual))

    def test_incomplete_rollout_cannot_pass_with_new_template_image(self):
        expected = self.deployments["mozip-api"]
        for field, value in [("observedGeneration", 1), ("updatedReplicas", 0), ("readyReplicas", 0), ("availableReplicas", 0), ("replicas", 2)]:
            with self.subTest(field=field):
                actual = copy.deepcopy(expected)
                actual["status"][field] = value
                self.assertTrue(recover.deployment_problems(expected, actual))

    def test_scaled_down_or_stalled_deployment_fails(self):
        expected = self.deployments["mozip-api"]
        actual = copy.deepcopy(expected)
        actual["spec"]["replicas"] = 0
        actual["status"] = {"observedGeneration": 2}
        self.assertTrue(recover.deployment_problems(expected, actual))
        actual = copy.deepcopy(expected)
        actual["status"]["conditions"] = [{"type": "Progressing", "status": "False", "reason": "ProgressDeadlineExceeded"}]
        self.assertTrue(recover.deployment_problems(expected, actual))

    def test_default_check_does_not_apply_and_reports_failure(self):
        client = FakeKubectl([], [])
        with patch.object(recover, "expected_state", return_value=(self.apps, self.deployments)), patch("sys.stdout", new_callable=io.StringIO):
            self.assertEqual(1, recover.recover(client))
        self.assertEqual([], client.mutations)

    def test_apply_only_bootstraps_root_and_checks_rollout(self):
        client = FakeKubectl([synced(a) for a in self.apps], list(self.deployments.values()))
        with patch.object(recover, "expected_state", return_value=(self.apps, self.deployments)), patch("sys.stdout", new_callable=io.StringIO):
            self.assertEqual(0, recover.recover(client, apply=True))
        self.assertEqual([("apply", "-f", str(recover.REPO / "k8s/argocd/root.yaml"))], client.mutations)

    def test_failed_recovery_times_out_without_rollback_or_delete(self):
        client = FakeKubectl([], [])
        with patch.object(recover, "expected_state", return_value=(self.apps, self.deployments)), patch("sys.stdout", new_callable=io.StringIO), patch.object(recover.time, "monotonic", side_effect=[0, 2]):
            self.assertEqual(1, recover.recover(client, apply=True, timeout=1))
        self.assertEqual(1, len(client.mutations))
        self.assertEqual("apply", client.mutations[0][0])

    def test_reads_multiple_kubectl_json_documents_and_list(self):
        self.assertEqual([{"kind": "Deployment"}, {"kind": "Application"}], recover.json_objects(
            '{"kind":"Deployment"}\n{"kind":"List","items":[{"kind":"Application"}]}\n'
        ))


class FakeKubectl:
    context = "test-cluster"

    def __init__(self, apps, deployments):
        self.apps = apps
        self.deployments = deployments
        self.mutations = []

    def get(self, resource, namespace):
        return self.apps if namespace == "argocd" else self.deployments

    def run(self, *args):
        self.mutations.append(args)
        return ""


if __name__ == "__main__":
    unittest.main()
