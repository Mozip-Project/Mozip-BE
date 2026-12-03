# PR 라벨과 담당자 자동 지정

PR Metadata Request는 PR 생성, 재열기, 제목 변경, 새 커밋에서 권한 없이 실행된다. 완료 후 기본 브랜치의 PR Metadata가 GitHub API로 현재 PR을 다시 조회하고 라벨과 담당자를 반영한다. 권한이 있는 작업은 PR 코드, 아티팩트, 제목을 실행하지 않는다.

PR Metadata는 `actions: read`, `pull-requests: write`, `issues: write`를 명시한다. PR 라벨과 담당자도 Issues API로 수정하지만 PR 쓰기 권한이 필요하다. `pull-requests: read`로 실행한 [실패 사례](https://github.com/Mozip-Project/Mozip-BE/actions/runs/47027038242)에서는 라벨 추가가 HTTP 403으로 거절됐다. 저장소 코드 쓰기 권한은 부여하지 않는다.

2026년 12월 2일 적용된 공개 저장소의 `pull_request_target` 기본 제한으로 기존 워크플로가 작업 시작 전에 실패했다. Actions 정책을 완화하지 않고 이벤트를 분리했다.

- 실패 사례: https://github.com/Mozip-Project/Mozip-BE/actions/runs/47006776810
- GitHub 정책: https://docs.github.com/en/actions/reference/security/securely-using-pull_request_target

`feat:`, `fix(scope):`, `feat!:`, 기존 `[FEAT]` 제목을 지원한다. 지원하는 타입이 변경되면 관리 대상 타입 라벨만 교체하고 다른 라벨은 유지한다. 담당자가 없고 작성자가 할당 가능한 일반 사용자일 때만 작성자를 추가한다. 기존 담당자와 봇 작성자는 유지한다.

포크 PR도 요청 워크플로가 성공하면 처리한다. GitHub가 외부 기여자의 실행 승인을 요구하면 먼저 승인해야 한다. 저장소, 워크플로 경로, 이벤트, 소스 저장소 ID, 브랜치, SHA를 검증하고 종료된 PR과 오래된 실행은 건너뛴다.

## 검증과 복구

`node --test .github/tests/*.test.cjs`로 라벨 변경, 중복 실행, 권한 경계, 포크 PR, 수동 실행을 검증한다.

실제 `workflow_run`은 워크플로가 기본 브랜치에 있어야 동작한다. 병합 후 테스트 PR에서 Request와 Metadata 모두 성공하는지 확인해야 한다. 로컬 테스트 통과만으로 실제 자동화 복구를 확정하지 않는다. 기존 PR은 Actions의 PR Metadata 수동 실행에서 PR 번호를 지정해 복구할 수 있다.
