#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

# 차트 업데이트는 values 변경과 함께 검증해서 반영한다.
LOKI_VERSION=21.6.4
GRAFANA_VERSION=14.7.0
ALLOY_VERSION=1.16.0
COMMUNITY_REPO=https://grafana-community.github.io/helm-charts
GRAFANA_REPO=https://grafana.github.io/helm-charts

kubectl get node k8s-worker >/dev/null
kubectl apply -f storage.yaml
kubectl -n monitoring get secret grafana-admin grafana-discord >/dev/null

kubectl -n monitoring create configmap mozip-monitoring-dashboard \
  --from-file=dashboard.json --from-file=performance-dashboard.json --dry-run=client -o yaml | kubectl apply -f -
kubectl -n monitoring create configmap mozip-monitoring-alerts \
  --from-file=rules.yaml=alerts.yaml --dry-run=client -o yaml | kubectl apply -f -

kubectl apply -f prometheus.yaml
kubectl -n monitoring rollout status deployment/mozip-prometheus --timeout=180s

helm upgrade --install loki loki --repo "$COMMUNITY_REPO" \
  --version "$LOKI_VERSION" -n monitoring -f loki-values.yaml --wait --timeout 5m
helm upgrade --install alloy alloy --repo "$GRAFANA_REPO" \
  --version "$ALLOY_VERSION" -n monitoring -f alloy-values.yaml --wait --timeout 5m
helm upgrade --install alloy-events alloy --repo "$GRAFANA_REPO" \
  --version "$ALLOY_VERSION" -n monitoring -f alloy-events-values.yaml --wait --timeout 5m
helm upgrade --install grafana grafana --repo "$COMMUNITY_REPO" \
  --version "$GRAFANA_VERSION" -n monitoring \
  -f grafana-values.yaml -f grafana-discord-values.yaml --wait --timeout 5m

# subPath의 알림 설정 파일은 재시작해야 새 ConfigMap을 읽는다.
kubectl -n monitoring rollout restart deployment/grafana
kubectl -n monitoring rollout status deployment/grafana --timeout=180s
kubectl -n monitoring get pods,pvc,ingress,certificate
