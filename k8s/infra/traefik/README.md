# HostPort Ingress 주소 게시

현재 Traefik은 공인 IP `1.201.111.3` 노드의 HostPort 80/443에서 요청을 받고 Service는 ClusterIP다. `publishedService`의 기본 주소 복사는 외부 주소가 없는 이 Service에서 Ingress 상태를 채우지 못한다. ArgoCD 3.6.1은 검증 Job이 성공해도 Ingress Healthy를 기다리므로, 실제 공인 진입 주소를 `ingressEndpoint.ip`로 게시한다. 상태 검사를 생략하거나 인증서 검증을 끄지 않는다.

DNS 또는 진입 노드 IP를 바꿀 때 `values.yaml`의 IP도 함께 갱신한다. 이 설정은 로드밸런서나 노드 이중화를 만드는 기능이 아니다.

## 적용

현재 설치 버전은 chart `42.3.2`, Traefik `v3.7.17`이다. control plane의 기존 Helm 저장소를 사용한다. `--reuse-values`로 기존 설정을 유지하며 아래 파일의 값만 덮어쓴다.

```bash
helm template traefik traefik/traefik --version 42.3.2 \
  --namespace traefik --values k8s/infra/traefik/values.yaml
helm upgrade traefik traefik/traefik --version 42.3.2 \
  --namespace traefik --reuse-values \
  --values k8s/infra/traefik/values.yaml --atomic --timeout 180s
kubectl -n traefik rollout status daemonset/traefik --timeout=60s
kubectl get ingress -A
kubectl -n argocd get applications
curl --fail https://api.mo-zip.com/api/health
curl --fail https://api-dev.mo-zip.com/api/health
```

단일 진입 노드이므로 DaemonSet 교체 동안 짧은 접속 공백이 가능하다. 기본 `maxSurge: 1`은 같은 노드의 HostPort 충돌로 새 파드를 배치하지 못하므로 `maxSurge: 0`, `maxUnavailable: 1`을 명시한다. 적용 후 두 API Ingress에 실제 공인 IP가 게시됐는지, ArgoCD Sync가 Succeeded인지, 기대 이미지 rollout과 HTTPS/GraphQL 검증 Job이 통과했는지 확인한다. 공개 경로 확인은 클러스터 밖에서 수행한다. 클러스터의 공인 IP hairpin 경로는 사용할 수 없어 검증 Job은 내부 Traefik 주소에 연결하되 공개 Host/SNI와 인증서 검증을 유지한다.

실패하면 `helm history traefik -n traefik`에서 직전 정상 revision을 확인하고 `helm rollback traefik <revision> -n traefik --wait --timeout 180s`로 복구한다. 주소 게시를 되돌리면 Ingress health 대기가 다시 발생할 수 있으므로 HTTP 복구와 ArgoCD 완료 여부를 따로 확인한다.

근거: [Traefik Kubernetes Ingress 설정](https://doc.traefik.io/traefik/reference/install-configuration/providers/kubernetes/kubernetes-ingress/), [ArgoCD Ingress health 조건](https://argo-cd.readthedocs.io/en/release-3.6/operator-manual/health/).
