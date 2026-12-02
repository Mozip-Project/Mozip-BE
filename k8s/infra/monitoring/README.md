# Mozip 로그 모니터링

Loki가 7일간 로그를 저장하고 Grafana가 조회와 Discord 알림을 제공한다. 이슈 #50의 범위이며, 프론트 전용 계정과 연동 오류 알림은 #111에서 추가한다.

## 구성

| Helm release | 고정 차트 버전 | 역할 |
|---|---|---|
| loki | grafana-community/loki 21.6.4 | Loki 3.7.11, Monolithic 1 replica, 파일시스템 저장 |
| alloy | grafana/alloy 1.16.0 | Alloy v1.22.0, 노드별 `/var/log/pods` 수집 |
| alloy-events | grafana/alloy 1.16.0 | 단일 Deployment에서 Kubernetes 이벤트 수집 |
| grafana | grafana-community/grafana 14.7.0 | Grafana 13.3.2, 대시보드와 알림 |

Promtail은 2026-03-02 지원 종료되어 Alloy를 사용한다. Loki/Grafana 차트는 현재 community 저장소에서 배포한다. 버전 변경 시 `install.sh`, values 주석과 이 표를 함께 갱신하고 렌더링과 실제 기동을 검증한다.

- 수집 범위: `mozip`, `mozip-dev`, `argocd`. 수집기 RBAC도 해당 네임스페이스의 pods 또는 events 조회로 제한한다. Secret 읽기 권한은 없다.
- Loki 라벨: namespace, app, pod, container, job, stream. traceId/userId는 인덱스 라벨로 만들지 않는다.
- API는 #114에서 dev/prod JSON 로그를 지원한다. 기존 prod 이미지와 worker의 패턴 로그도 원문 그대로 수집한다. 대시보드 ERROR 카운트는 두 형식을 지원한다.
- Loki는 ClusterIP로만 제공하고 외부 Ingress는 Grafana 하나다. Loki 자체 인증은 없으므로 신뢰하는 클러스터 내부에서만 접근한다.
- Grafana 익명 접근과 회원가입을 끈다. Viewer 계정만으로 namespace별 데이터 접근이 제한되지는 않으므로 프론트 접근 격리는 #111에서 별도로 설계한다.
- 기존 cert-manager/Traefik과 같은 수동 Helm 방식이다. 이 경로는 ArgoCD 앱에 추가하지 않는다.

## 저장소와 용량

현재 클러스터에 StorageClass가 없어 `monitoring-local`과 정적 local PV를 사용한다. `k8s-worker`의 `/var/lib/mozip-monitoring/loki`(20Gi), `grafana`(2Gi)를 바인딩하며 PV 정책은 Retain이다. Loki StatefulSet의 PVC 자동 삭제도 끈다.

local PV의 용량 표시는 디스크 할당량 제한이 아니다. 두 볼륨은 worker의 루트 디스크를 공유하므로 `df -h /var/lib/mozip-monitoring`과 `sudo du -sh /var/lib/mozip-monitoring/*`를 확인한다. 7일 보관은 compactor가 지연 삭제하며 디스크 가득 참을 막는 하드 한도가 아니다. 저장량이 늘면 디스크/오브젝트 스토리지 확장이 필요하다.

worker가 사라지면 로그 저장소와 Grafana도 중단된다. 노드 교체 전 두 디렉터리를 백업하고 복원한다. 이 구성은 고가용성이 아니며 Grafana 자체 장애는 같은 Grafana로 알릴 수 없다. 외부 가용성 감지는 별도로 둔다.

기본 requests 합계는 2노드 기준 CPU 325m, 메모리 1088Mi다. limits는 Loki 1Gi, Grafana 512Mi, Alloy 노드당 256Mi, 이벤트 수집기 128Mi다.

## 설치

1. `grafana.mo-zip.com` A 레코드를 Traefik이 노출된 worker 공인 IP로 연결한다. DNS는 가비아에서 관리한다. cert-manager의 `letsencrypt-prod`가 HTTP-01로 인증하므로 80/443 접근이 필요하다.
2. worker에서 전용 디렉터리를 만든다. 기존 데이터가 있으면 삭제하거나 덮어쓰지 않는다.

```bash
sudo install -d -m 0750 -o 10001 -g 10001 /var/lib/mozip-monitoring/loki
sudo install -d -m 0750 -o 472 -g 472 /var/lib/mozip-monitoring/grafana
```

3. control plane에서 이 브랜치를 받은 후 네임스페이스와 저장소를 만든다.

```bash
kubectl apply -f k8s/infra/monitoring/storage.yaml
```

4. `secret.example.yaml`을 참고해 `grafana-admin`과 `grafana-discord` Secret을 만든다. 실제 YAML은 Git에 넣지 않는다. Discord contact point는 채널 `1563428982815195276`의 incoming webhook을 사용한다. 관리자 비밀번호는 무작위로 생성하며 `admin-password`, 계정명은 `admin-user`, 웹훅은 `webhook-url` 키에 저장한다. 기존 Grafana DB가 있으면 Secret 변경만으로 관리자 비밀번호가 바뀌지 않는다.
5. Helm 3.22.1과 kubectl로 설치한다. 스크립트는 현재 kubectl context에 적용하므로 대상 클러스터를 먼저 확인한다.

```bash
kubectl config current-context
bash k8s/infra/monitoring/install.sh
kubectl -n monitoring wait --for=condition=Ready certificate/grafana-tls --timeout=180s
```

Helm release와 ConfigMap으로 대시보드/알림을 provision한다. 대시보드와 알림 규칙 수정은 Git 파일에서 하고 `install.sh`를 다시 실행한다. 웹훅 변경 후에도 Grafana를 재시작해야 한다. 다른 수동 notification policy를 추가했다면 재설치 전에 확인한다. 파일의 정책이 적용된다.

## 확인과 사용

- `https://grafana.mo-zip.com`에 로그인하고 **Mozip → Mozip logs**를 연다.
- namespace와 app을 선택해 API/worker/ArgoCD 로그를 본다. traceId 입력칸을 비우면 전체 로그다. 실시간 tail은 Explore에서 Loki를 선택한 뒤 Live로 전환한다.
- traceId는 로그 원문 검색이므로 다른 필드의 같은 문자열도 검색될 수 있다. JSON API 로그만 정확히 찾으려면 `{namespace="mozip-dev",app="mozip-api"} | json | traceId="찾을 값"`을 사용한다.
- Alerting에서 네 가지 규칙의 상태와 Discord contact point를 확인한다. 테스트 알림은 실제 채널에 메시지를 보내므로 채널 담당자와 확인 후 실행한다.

```bash
kubectl -n monitoring get pods,pvc,ingress,certificate
kubectl -n monitoring logs statefulset/loki --tail=50
kubectl -n monitoring logs deployment/alloy-events --tail=50
kubectl -n monitoring logs daemonset/alloy --all-pods=true --tail=50
kubectl -n monitoring logs deployment/grafana --tail=50
kubectl -n monitoring port-forward service/loki 3100:3100
```

다른 터미널에서 `curl -fsS http://127.0.0.1:3100/ready`와 `/loki/api/v1/labels`를 확인한다. 로그 내용에는 사용자 정보가 있을 수 있어 외부에 공유할 때 원문을 그대로 붙이지 않는다.

관리자 계정은 `admin`이다. 비밀번호는 접근 권한이 있는 control plane 터미널에서 아래 명령으로 확인한다. 출력값을 이슈나 채팅에 붙이지 않는다.

```bash
kubectl -n monitoring get secret grafana-admin -o jsonpath='{.data.admin-password}' | base64 -d
```

## 변경 검증

`helm lint`와 `helm template`에 `install.sh`의 고정 차트 버전과 각 values 파일을 사용한다. Alloy는 해당 이미지의 `alloy validate`, Loki는 렌더링한 `config.yaml`을 `-verify-config=true`로 검사한다. Grafana 설정은 문법 검사만으로 충분하지 않으므로 같은 버전으로 실제 기동해 provisioning 오류가 없는지 확인한다.

최초 구축 시 격리된 Loki/Grafana 컨테이너에서 다음을 확인했다. 이 과정에서는 Discord 전송을 끄고 합성 로그만 사용했다.

- 빈 스트림에서 ERROR/BackOff는 정상이고 prod/dev의 로그 없음은 각각 감지된다.
- JSON ERROR 5건과 기존 패턴 ERROR 1건은 6건으로 집계되고 INFO는 제외된다.
- 재시작 BackOff는 감지하고 이미지 다운로드 BackOff는 제외한다.
- dev 로그가 들어오면 dev의 로그 없음만 해소되고 prod 경고는 유지된다.
- 대시보드 3개 패널, Loki 데이터소스, 알림 규칙 4개와 Grafana 임계값 표현식이 정상 처리된다.

이어서 실제 클러스터에서 PVC 바인딩, 파드 Ready, 세 네임스페이스 수집, Loki 데이터소스 연결, HTTPS 인증서를 확인한다.

2026-12-01 최초 설치에서 위 항목을 확인했고, 채널 담당자의 승인 후 Grafana contact point 테스트 1건이 Discord에 도착한 것도 확인했다.

## 알림 기준

| 알림 종류 | 조건 | 해석 |
|---|---|---|
| API ERROR 증가 | namespace별 5분 ERROR 5건 이상, 2분 지속 | 예외 로그를 확인한다. JSON과 기존 패턴 로그 모두 집계한다. |
| 재시작 BackOff | 5분 내 `BackOff` + `restarting failed container` 이벤트, 2분 지속 | 실제 재시작 횟수 메트릭이 아닌 이벤트 기반 감지다. ImagePullBackOff는 제외한다. |
| API 로그 없음 | prod 15분, dev 24시간 무로그, 추가 5분 지속 | 트래픽 부재, 수집 중단, 앱 장애를 구분해서 확인한다. 헬스 체크 로그는 제외되어 정상 상태에서도 발생할 수 있다. |

쿼리 오류는 Error 상태로 남긴다. ERROR/BackOff가 없으면 정상이다. 로그 없음은 `absent_over_time`으로 스트림 자체가 사라진 경우도 감지하며 prod/dev를 따로 평가한다. 이벤트 수집기 재시작 시 API의 기존 이벤트가 다시 전달될 수 있다.

## 제거와 복원

알림 수신 중단을 먼저 공지한 뒤 다음 순서로 release를 내린다.

```bash
helm uninstall grafana alloy-events alloy loki -n monitoring
```

namespace, PVC, PV, Secret과 worker의 데이터 디렉터리는 그대로 둔다. `storage.yaml` 전체를 delete하거나 namespace를 지우지 않는다. 같은 release 이름으로 `install.sh`를 실행하면 남아 있는 PVC와 DB를 다시 사용한다. PV가 Released라면 기존 데이터의 소유권과 백업을 확인한 후 수동으로 재바인딩한다. 데이터를 폐기하는 명령은 이 문서에 포함하지 않는다.

## 근거

- [Promtail 지원 종료](https://grafana.com/docs/loki/latest/send-data/promtail/)
- [Loki monolithic Helm 설치](https://grafana.com/docs/loki/latest/setup/install/helm/install-monolithic/)
- [Alloy Kubernetes 이벤트 수집](https://grafana.com/docs/alloy/latest/reference/components/loki/loki.source.kubernetes_events/)
- [Grafana 알림 파일 provisioning](https://grafana.com/docs/grafana/latest/alerting/set-up/provision-alerting-resources/file-provisioning/)
# 성능 메트릭 추가 (#212)

Prometheus 설정은 `prometheus.yaml`, Grafana 대시보드는 `performance-dashboard.json`에 있다. 기존 `install.sh`가 함께 설치한다. `/var/lib/mozip-monitoring/prometheus` 준비, 관리 포트 접근 범위, 보존/단일 노드 한계는 [적용 절차](../../../docs/operations/reliability.md)를 먼저 확인한다. [실제 부하 측정](../../../docs/performance/README.md)과 클러스터 운영 측정은 구분한다.
