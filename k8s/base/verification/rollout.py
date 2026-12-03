"""Shared rollout checks for the recovery CLI and in-cluster verification Job."""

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
