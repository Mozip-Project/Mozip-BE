# ArgoCD Application 정의

## 파일

| 파일 | Application | 보는 경로 | 배포 네임스페이스 |
|---|---|---|---|
| `root.yaml` | `root` | `k8s/argocd` (이 폴더) | `argocd` |
| `application-dev.yaml` | `mozip-dev` | `k8s/overlays/dev` | `mozip-dev` |
| `application-prod.yaml` | `mozip` | `k8s/overlays/prod` | `mozip` |

`root`가 이 폴더를 동기화하므로 `application-*.yaml`을 고쳐 develop에 머지하면 클러스터의 Application 객체도 따라 바뀜. `root` 자신도 이 폴더에 있어 함께 관리됨.

## 운영 배포 중단 원인 (#138)

2026-12-01 확인 시 Git에는 #49의 수정이 있었지만 클러스터에는 `root`가 없었다. 운영 `mozip`은 없어진 `k8s/app`을 계속 바라봐 `ComparisonError`가 발생했고, API는 11월 17일 이미지에 머물렀으며 worker는 생성되지 않았다. 개발 Application만 정상 동기화되고 있었다.

`Release Prod`는 이미지 게시와 `k8s/overlays/prod/kustomization.yaml` 갱신까지 수행한다. Actions 성공은 클러스터 배포 완료를 뜻하지 않는다. 현재 dev와 prod 모두 `develop`을 추적하며, 각 overlay의 이미지 태그로 배포 버전이 정해진다.

## 읽기 전용 점검

control plane처럼 운영 클러스터에 접근할 수 있는 환경에서 Python 3.9 이상과 `kubectl`을 사용한다. 별도 Python 패키지는 필요 없다. 인자에는 `kubectl config get-contexts`로 확인한 운영 context 이름을 넣는다.

```bash
cd ~/Mozip-BE
git switch develop
git pull --ff-only origin develop
kubectl config get-contexts
python3 -B k8s/argocd/recover.py --context <운영-context>
```

기본 실행은 변경 없이 다음 항목을 검사하고, 하나라도 불일치하면 종료 코드 1을 반환한다.

- Git에 정의된 root/dev/prod Application의 source, destination, 자동 동기화 설정
- 세 Application의 `Synced` 상태, 현재 source를 비교한 결과인지, 동기화 오류 또는 진행 중인 작업 유무
- 운영 API와 worker Deployment 존재 여부, 로컬 prod overlay에 지정된 컨테이너 이미지와의 일치
- Deployment의 최신 generation 반영, 모든 replica의 업데이트/Ready/Available 상태, 이전 replica 잔존 여부

기대 이미지는 실행 중인 체크아웃에서 읽는다. 실행 도중 새 배포가 진행되면 불일치할 수 있으므로 최신 `develop`으로 갱신한 뒤 다시 점검한다. 다른 머신에서 실행할 때도 같은 최신 체크아웃을 사용한다. Secret 값은 조회하거나 출력하지 않는다.

이 스크립트는 동기화 결과와 Deployment 상태를 검사한다. HostPort Ingress의 주소 게시가 빠지면 Sync Job 성공 후에도 ArgoCD가 Ingress health를 기다릴 수 있다. [Traefik 적용 절차](../infra/traefik/README.md)에 따라 실제 진입 주소를 게시한다. 외부 HTTPS 연결과 사용자 기능 검증은 아래 완료 기준에서 별도로 확인한다.

## 초기 적용 누락 복구

PR을 머지해도 기존 클러스터의 `root`가 저절로 생기지는 않는다. 최초 한 번 아래 절차를 실행해야 한다. 이미 존재하는 Application은 그대로 이어받으며 삭제 후 다시 만들지 않는다.

### 실행 전 준비

- [ ] 운영 DB 백업과 적용 이력을 확인하고, [DB 적용 규칙](../../db/README.md)에 따라 아직 적용하지 않은 `db/ddl`을 파일 이름 순으로 적용한다. 기존 DB에서 `000_baseline.sql`을 다시 실행하지 않는다. 스크립트는 DB를 변경하거나 DDL 적용 여부를 판정하지 않는다.
- [ ] 운영 `mozip-secret`, `ghcr-secret` 존재와 유효성을 확인한다. DB 연결, Redis 인증, JWT, 외부 서비스 자격 증명을 운영용으로 준비한다. Secret 값은 이슈나 명령 실행 로그에 남기지 않는다.
- [ ] `kubectl kustomize k8s/overlays/prod`로 배포할 이미지, 리소스, Ingress 변경을 검토한다. 오래된 운영 리소스는 `prune: true`에 의해 정리될 수 있다.
- [ ] Secret에 ConfigMap과 동일한 키가 있으면 뒤에 선언된 `envFrom`의 Secret 값이 우선한다. 특히 `MAIL_PROVIDER`의 실제 적용값을 확인한다. SES 연결과 메일 수신 검증은 #137에서 진행한다.
- [ ] root가 dev/prod Application 모두를 관리하므로 두 환경의 Application 변경을 확인하고, 진행 중인 수동 롤백이 없는지 확인한다.

### 복구와 확인

```bash
# 앞의 DB/Secret 준비와 변경 검토가 끝난 뒤에만 실행
python3 -B k8s/argocd/recover.py --context <운영-context> --apply --timeout 600
```

`--apply`는 저장소의 `root.yaml`을 적용하고 최대 600초 동안 위 점검 항목의 통과를 기다린다. root가 `k8s/argocd`를 읽으면서 운영 경로를 `k8s/overlays/prod`로 고치고 API/worker를 자동 동기화한다. 이 명령은 실제 운영 롤아웃을 시작한다.

시간 초과나 오류가 나면 종료 코드 1을 반환한다. 이미 시작한 동기화는 계속될 수 있으며 자동 롤백이나 리소스 삭제는 하지 않는다. 출력된 Application 조건, Deployment 상태와 파드 로그를 확인하고 원인을 해결한다. `--apply` 없이 다시 실행해 결과를 검증할 수 있다.

### 완료 기준

- [ ] 읽기 전용 점검이 종료 코드 0으로 끝나고 API/worker 이미지가 기대 태그와 일치한다.
- [ ] `curl --fail --show-error https://api.mo-zip.com/api/health`가 성공한다.
- [ ] 로그인 등 필요한 운영 흐름을 확인한다. 단순 health 응답은 DB 스키마, 외부 서비스, 메일 수신까지 검증하지 않는다.
- [ ] 실행 시각, 적용한 Git 커밋과 DDL, API/worker 이미지, 점검 결과를 작업 이슈에 기록한다. 실제 복구 전에는 운영 배포 완료로 표시하지 않는다.

복구 검증 코드의 테스트는 다음 명령으로 실행한다. CI에서도 동일하게 실행한다.

```bash
python3 -B -m unittest discover -s k8s/argocd/tests -v
```

참고: [ArgoCD App of Apps](https://argo-cd.readthedocs.io/en/stable/operator-manual/cluster-bootstrapping/), [Kubernetes Deployment 완료 조건](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/#complete-deployment).

## 롤백은 어떻게 하나?

- 기본은 Git으로 되돌림. 문제가 된 이미지 태그 커밋(`chore: update dev image tag ...`)을 revert해서 develop에 머지하면 자동 동기화로 이전 이미지가 올라감
- ArgoCD 화면의 Rollback은 그 앱의 자동 동기화를 꺼야 쓸 수 있음
  - 그런데 `root`가 `selfHeal: true`로 `application-*.yaml`을 계속 맞추고 있어서 앱의 자동 동기화만 끄면 `root`가 곧바로 다시 켬
  - 그래서 `root` 자동 동기화를 먼저 끄고 진행함

```bash
# root 자동 동기화 끄기 (root는 자기 자신도 관리하지만 동기화가 꺼져 있으면 되돌리지 않음)
kubectl patch application root -n argocd --type merge -p '{"spec":{"syncPolicy":null}}'
# 그다음 대상 앱의 자동 동기화를 끄고 화면에서 Rollback
kubectl patch application mozip -n argocd --type merge -p '{"spec":{"syncPolicy":{"automated":null}}}'
```

- 끝나면 원인 커밋을 revert해 머지하고 `kubectl apply -f k8s/argocd/root.yaml`로 `root`를 되살림. `root`가 다시 돌면 앱의 자동 동기화도 파일대로 켜짐

## 지울 때

Application 파일을 지우고 머지해도 `root`는 `prune: false`이고 `application-*.yaml`에 `Delete=false` 어노테이션이 있어 클러스터의 Application을 지우지 않음. 실제로 내리려면 직접 삭제.

```bash
kubectl delete application <이름> -n argocd
```

`application-*.yaml`에는 `resources-finalizer`가 있어 Application을 지우면 그 앱이 배포한 리소스(디플로이먼트 등)도 함께 지워짐. prod는 특히 주의.

`root`를 지울 때도 조심해야 함.

- `argocd app delete root`는 기본이 cascade라 `root`가 만든 리소스, 곧 `mozip-dev`와 `mozip` Application까지 지우려 함
- 그러면 위 finalizer 때문에 dev와 prod 배포가 통째로 내려감. `Delete=false` 어노테이션이 이걸 막지만 그래도 아래처럼 지움

```bash
argocd app delete root --cascade=false
# 또는 (root에는 finalizer가 없어서 kubectl 삭제는 하위 Application을 건드리지 않음)
kubectl delete application root -n argocd
```
