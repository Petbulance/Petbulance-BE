# 001. CI에서 돌릴 수 있는 단위 테스트 기준선 복구

| 항목 | 내용 |
|---|---|
| 작성일 | 2026-12-15 |
| 로드맵 단계 | 0 기반 정비 |
| 도메인 | 공통(테스트·CI), post, comment |
| 관련 PR·커밋 | 미커밋 (브랜치 `chore/phase0-test-foundation`) |
| 상태 | 구현 완료, GitHub Actions 첫 실행은 아직 안 함 |
| 측정 | 측정함 (테스트 통과·실패 개수) |

## 자소서용 한 줄 요약

> CI가 테스트를 건너뛰는 동안 단위 테스트 20개 중 13개(65%)가 서비스 변경을 따라가지 못해 깨져 있었고, 외부 환경이 필요한 테스트를 분리한 뒤 이를 복구해 PR마다 단위 테스트 22개를 실행하는 CI 기반을 만들었다.
>
> (GitHub Actions에서 첫 실행 결과를 확인한 뒤에 사용한다. 아래 "한계" 참고.)

---

## S — Situation (상황)

- 배포 워크플로가 `./gradlew clean build -x test`로 테스트를 건너뛴다. ([deploy.yml](../../.github/workflows/deploy.yml)) PR 단계의 CI는 없었다.
- 테스트 14개 파일 중 `@SpringBootTest` 10개는 실제 DB·Redis·S3와 `.gitignore`된 `application-test.properties`가 있어야 돌아간다. 일부는 JWT와 S3 presigned URL을 로그에 찍어 보는 수동 도구에 가깝다. ([ReviewServiceTest.java](../../src/test/java/com/example/Petbulance_BE/domain/review/service/ReviewServiceTest.java))
- 이 상태에서 `./gradlew test`를 실제로 돌려 본 적이 없어, 테스트가 얼마나 깨져 있는지 알 수 없었다.
- 이후 단계(검색 쿼리 최적화, 병원 분리)는 리팩터링이 많아서, 회귀를 잡아줄 신뢰할 수 있는 테스트 기준선이 먼저 필요했다.

## T — Task (과제)

- 현재 테스트 상태를 측정해 기준선을 확보한다.
- PR마다 외부 환경(비밀 설정, DB, S3) 없이 돌릴 수 있고, 결과를 믿을 수 있는 테스트 묶음을 만든다.
- 제약: 로컬에 `application.yml`이 없고 Docker 엔진이 꺼져 있었다. 팀 프로젝트라 deploy.yml(운영 배포)은 건드리지 않는다.

## A — Action (행동)

### 검토한 대안

| 대안 | 장점 | 단점 | 채택 |
|---|---|---|---|
| A. 외부 환경이 필요한 테스트는 `integration` 태그로 분리하고, 깨진 단위 테스트는 복구해서 PR CI는 단위 테스트만 실행 | 외부 비밀 없이 재현 가능. 회귀 방지 효과가 바로 생김 | 통합 테스트 34개는 여전히 CI 밖 | O |
| B. 실패하는 테스트를 전부 `@Disabled` 처리 | 가장 빠르다 | 복구할 수 있는 단위 테스트까지 꺼서 회귀 방지 효과가 없다 | X |
| C. CI에서 secrets로 `application-test.properties`를 만들고 MySQL·Redis 서비스 컨테이너를 띄워 `@SpringBootTest`를 전부 실행 | 가장 포괄적 | S3, Firebase, OAuth 비밀이 필요하다. 일부 테스트가 특정 사용자 UUID와 실제 S3 호출에 의존해 재현 불가능하다. PR에 비밀을 노출할 위험이 있다 | X |
| D. 깨진 테스트 삭제 | 가장 간단하다 | 테스트가 담고 있던 의도 정보가 사라진다 | X |

### 선택한 이유

- 목표는 "PR마다 믿을 수 있는 초록/빨강 신호"다. 외부 의존이 없는 테스트부터 확보하는 게 그 목표에 가장 빠르다.
- 통합 테스트는 버리는 게 아니라 태그로 분리해 두고(`./gradlew integrationTest`), Testcontainers 기반으로 다시 세우는 후속 작업(로드맵 0단계 뒤쪽)에서 복구한다.
- 감수한 트레이드오프: 통합 테스트 34개가 당분간 어디서도 자동 실행되지 않는다.

### 구현한 내용

1. `@SpringBootTest` 10개 클래스에 `@Tag("integration")`을 붙이고, 기본 `test` 태스크에서 제외했다. 같은 태그만 도는 `integrationTest` 태스크를 추가했다. ([build.gradle](../../build.gradle))
2. 깨진 Mockito 단위 테스트 13개를 복구했다. 원인은 모두 서비스에 의존성이 추가된 뒤 테스트가 갱신되지 않은 것이었다.
   - `PostLikeService`, `PostCommentService`에 알림·FCM이 추가됐는데 mock이 없었고, `Post.getUser()`가 null이었다.
   - `PostCommentService.deletePostComment`에 작성자 검증(`UserUtil.getCurrentUser()`)이 추가됐다.
   - `PostCommentService.postCommentList`가 `S3Service`, `PostCommentCountRepository`를 쓰게 됐다.
3. 서비스에서 DTO와 `Topic`으로 옮겨간 검증 2건은 서비스 호출 테스트로는 검증할 수 없어서, 같은 의도를 새 위치에서 검증하도록 이식했다.
   - 제목·본문 공백 → `CreatePostReqDto`의 `@NotBlank` (Bean Validation 직접 호출)
   - 잘못된 카테고리 → `Topic.fromString`이 `INVALID_BOARD_OR_CATEGORY`를 던지는지
4. 새로 2건을 추가했다. S3에 없는 이미지로 글을 쓰면 거부되는지, 다른 사람의 댓글을 삭제하면 `FORBIDDEN_COMMENT_ACCESS`가 나는지.
5. PR에서 컴파일과 단위 테스트를 실행하는 워크플로를 추가했다. ([ci.yml](../../.github/workflows/ci.yml))

### 시행착오

- 처음에는 47개 실패가 모두 `spring.jwt.secret` 같은 설정 누락 때문이라고 가정했다. 그런데 설정이 필요 없는 Mockito 테스트 13개도 실패하고 있었다. 리포트 XML에서 실패 메시지를 확인해서 원인이 "서비스 변경을 따라가지 못한 테스트"임을 알았다.
- 테스트 하나(`PostServiceTest`의 제목·본문 공백)는 서비스가 더 이상 그 검증을 하지 않아서, 기대값만 고치면 테스트가 무의미해진다. 검증이 어디로 옮겨갔는지 찾아 그 위치로 이식했다.

## R — Result (결과)

### 측정

**측정 대상**

| 지표 | 정의 | 도구 |
|---|---|---|
| 테스트 수, 실패 수 | `./gradlew test`가 만든 JUnit XML 리포트(`build/test-results/test/*.xml`)의 `tests`, `failures`, `errors`, `skipped` 합계 | Gradle, JUnit Platform |

**측정 환경**

| 항목 | 값 |
|---|---|
| 측정 일시 | 2026-12-15 |
| 측정 대상 위치 | 로컬 개발 PC |
| 하드웨어·OS | Windows 11 (10.0.26300) |
| JDK / Spring Boot / Gradle | Oracle JDK 17.0.12+8 / 3.5.6 / 8.14.3 (`--no-daemon`) |
| 외부 환경 | 없음. `application.yml`, `application-test.properties` 없음. DB·Redis·S3 접근 없음. Docker 엔진 꺼짐 |
| 측정 커밋 | 전: `develop` HEAD `1f1ebc1` (작업 트리 깨끗함) / 후: 브랜치 `chore/phase0-test-foundation`의 작업 트리(미커밋) |
| 반복 | 전후 각 1회. 결과가 환경 의존이 아닌 단위 테스트라 반복 편차는 확인하지 않았다 |
| 전후 조건 동일 여부 | 동일 PC, 동일 도구 버전, 동일 명령(`./gradlew test`). 단, 후는 `integration` 태그 테스트를 제외하는 설정이 추가된 상태다 |

**결과**

| 구분 | 전 | 후 |
|---|---|---|
| 기본 `test`로 실행된 테스트 | 54 | 22 |
| 통과 | 7 | 22 |
| 실패 | 47 | 0 |
| 단위(Mockito) 테스트 | 20개 중 13개 실패 (65%) | 22개 전부 통과 |
| 통합(`@SpringBootTest`) 테스트 | 34개 전부 실패 | 34개 기본 실행에서 제외, 환경이 없어서 여전히 실패 상태 |

해석상 주의: "47개를 고쳤다"가 아니다. 47개 중 13개(단위 테스트)를 복구했고, 나머지 34개는 외부 환경이 필요해서 기본 실행에서 분리한 것이다. 실행 시간은 비교하지 않았다. 전 측정에는 컴파일과 Gradle 초기 준비가 포함돼 있어 조건이 같지 않다.

**재현 방법**

```
./gradlew test --no-daemon --console=plain
# 리포트: build/test-results/test/*.xml
# 통합 테스트 목록 확인: ./gradlew integrationTest --dry-run
```

### 정성적 결과

- `./gradlew test`가 `application.yml` 없이 초록이 된다. PR 단계에서 이를 검증하는 워크플로가 생겼다.
- "서비스 의존성이 늘어도 테스트가 따라가는지"를 PR마다 알 수 있게 됐다.

### 한계와 아쉬운 점

- **GitHub Actions에서 아직 실행하지 않았다.** 로컬 Windows에서만 확인했고 Linux 러너 결과는 미확인이다. 첫 PR에서 확인해야 한다. 이 확인 전에는 자소서에 "CI를 구축했다"고 쓰지 않는다.
- CI를 필수 체크로 만드는 브랜치 보호 규칙은 설정하지 않았다. 저장소 관리자 권한이 필요하다.
- 단위 테스트 22개는 post, comment 서비스에만 있다. 병원, 리뷰, 사용자 서비스는 단위 테스트가 없다. 커버리지는 측정하지 않았다(JaCoCo 없음).
- 통합 테스트 34개는 복구하지 못했다. Testcontainers 하네스를 만든 뒤 새로 세울 계획이다. 일부(예: `ReviewServiceTest`)는 테스트가 아니라 수동 도구라서 복구 대신 정리가 맞을 수 있다.
- 복구한 테스트가 실제로 회귀를 잡는지(예: 코드를 일부러 망가뜨려 보는 변이 검증)는 하지 않았다.

---

## 면접 예상 질문

1. 왜 실패하는 테스트를 모두 꺼두지 않고 복구했나요? 어떤 기준으로 복구와 이식을 나눴나요?
2. 통합 테스트를 CI에 넣지 않은 이유는 무엇이고, 어떻게 다시 CI에 넣을 계획인가요?
3. "47개 실패를 0으로"라고 말하면 안 되는 이유는 무엇인가요?
4. 테스트가 서비스 변경을 따라가지 못하는 문제를 어떻게 예방하나요?

## 자소서 문장 초안

(GitHub Actions 첫 실행 확인 후 사용)

배포 파이프라인이 테스트를 건너뛰는 상태에서 `./gradlew test`를 실제로 실행해 보니 단위 테스트 20개 중 13개가 서비스 변경을 따라가지 못해 깨져 있었습니다. 외부 DB·S3가 필요한 통합 테스트는 태그로 분리하고, 깨진 단위 테스트는 의도를 보존해 복구했습니다. 서비스에서 DTO로 옮겨간 검증은 새 위치에서 검증하도록 이식했습니다. 그 결과 비밀 설정 없이 PR마다 단위 테스트 22개를 실행하는 CI 기반을 만들었습니다.
