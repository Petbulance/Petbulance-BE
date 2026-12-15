# 002. "지금" 시각을 주입 가능한 Clock으로 통일 (영업 중 판정·대시보드 날짜)

| 항목 | 내용 |
|---|---|
| 작성일 | 2026-12-15 |
| 로드맵 단계 | 0 기반 정비 (1단계 "영업시간 도메인 객체"의 선행 작업) |
| 도메인 | hospital, dashboard, review(일일 제한), admin(탈퇴 정리 스케줄러) |
| 관련 PR·커밋 | 미커밋 (브랜치 `chore/phase0-test-foundation`) |
| 상태 | 구현 완료. Spring 컨텍스트 기동 확인은 못 함 (한계 참고) |
| 측정 | 측정함 (테스트 개수, 변이 검증). 운영 동작·성능은 미측정 |

## 자소서용 한 줄 요약

> 병원 검색의 "영업 중" 판정이 시스템 시계와 JVM 타임존 플래그(`-Duser.timezone`)에 직접 기대고 있어 단위 테스트가 하나도 없었다. `Clock`을 주입하는 구조로 바꿔, 시각을 고정한 병원 서비스 단위 테스트 5개를 추가했고, 주입 코드를 되돌리면 그 중 4개가 실패하는 것까지 확인했다.

(수치는 "테스트 5개, 되돌렸을 때 4개 실패"뿐이다. "버그를 고쳤다"가 아니라 "고정 가능한 구조로 바꿨다"가 정확한 표현이다.)

---

## S — Situation (상황)

- 병원 검색의 `isOpenNow`와 다음 영업일 표시는 `LocalDate.now()`, `LocalTime.now()`를 직접 호출해 계산한다. 호출 위치는 서비스 4곳([HospitalService.java](../../src/main/java/com/example/Petbulance_BE/domain/hospital/service/HospitalService.java))과 쿼리 구현 2곳([HospitalRepositoryCustomImpl.java](../../src/main/java/com/example/Petbulance_BE/domain/hospital/repository/HospitalRepositoryCustomImpl.java))이다.
- 날짜와 시각을 **별도 호출 두 번**으로 얻는다. 자정 직전에 두 호출 사이로 날짜가 넘어가면 "전날 요일 + 다음 날 시각"이 조합될 수 있다. (이론상의 가능성이며 실제로 발생한 것을 확인하지는 않았다.)
- 운영은 `-Duser.timezone=Asia/Seoul`을 컨테이너 환경변수로 넘겨서 한국 시간을 맞춘다. ([deploy.yml](../../.github/workflows/deploy.yml)) 즉 코드의 정확성이 코드 밖의 실행 플래그에 숨어서 의존한다. 이 플래그가 빠진 환경(새 배포 환경, 로컬 개발 PC)에서는 요일, 영업시간, 대시보드 일별 Redis 키, `@Scheduled` 크론이 UTC 기준으로 어긋난다. (추론이며 어긋난 사례를 관측한 것은 아니다.)
- 시스템 시계를 직접 읽기 때문에 테스트에서 "월요일 14:00"을 만들 수 없다. 실제로 병원 서비스를 대상으로 한 단위 테스트가 없었다. ([STAR 001](001-ci-unit-test-baseline.md)의 한계에도 적었다.)
- 규모: `develop` HEAD 기준 `now()`가 들어간 줄이 main 소스에 57줄(31개 파일)이다. 이 중 1줄은 JPQL 안의 DB 함수(`TermsJpaRepository`)라 자바 코드의 `now()`는 56줄이다.

## T — Task (과제)

- 비즈니스 시각(영업 중 판정, 일별 대시보드 키, 일일 제한 키, 탈퇴 정리 기준일)을 한 곳에서 주입받게 해서, 테스트에서 고정할 수 있고 JVM 타임존에 흔들리지 않게 한다.
- 제약:
  - 운영 동작을 바꾸지 않는다. 운영 JVM은 이미 한국 시간이라 결과가 같아야 한다.
  - 인프라 작업은 보류 중이라 `deploy.yml`은 건드리지 않는다.
  - 범위를 영업 중 판정과 대시보드·스케줄러로 한정한다. 엔티티 생성 시각, 제재 만료 판정 등은 이번에 옮기지 않는다.

## A — Action (행동)

### 검토한 대안

| 대안 | 장점 | 단점 | 채택 |
|---|---|---|---|
| A. `java.time.Clock` 빈을 만들어 생성자 주입 | JDK 표준이라 의존성 추가가 없다. 테스트에서 `Clock.fixed`로 바꿔 끼운다. 타임존도 한 곳에서 정한다 | 호출하는 클래스마다 생성자 인자가 늘어난다. 기존 호출을 하나씩 고쳐야 한다 | O |
| B. `TimeUtil.now()` 같은 정적 유틸 + 테스트용 setter | 호출부 수정이 가장 적다 | 전역 가변 상태라 테스트끼리 간섭할 수 있고(병렬 실행 시 특히), 어디가 시간에 의존하는지 생성자에 드러나지 않는다 | X |
| C. `-Duser.timezone` 플래그만 유지하고 코드는 그대로 | 코드 변경이 없다 | 테스트에서 시각을 고정할 수 없고, 환경 의존이 그대로 남는다 | X |
| D. 테스트에서 `LocalDate.now()`를 정적 모킹 | 프로덕션 코드를 안 고친다 | JDK 시간 클래스의 정적 모킹은 취약하고, 시간 의존 자체는 코드에 남는다 | X |

### 선택한 이유

- 목표가 "시각을 고정해서 판정 로직을 단위 테스트한다"이므로, 시각을 인자로 받는 구조가 가장 직접적이다. `Clock`은 그 용도의 표준이다.
- 호출부를 고치는 비용은 있지만, 영업시간 도메인 객체를 만드는 1단계 작업에서 같은 코드를 다시 건드리게 되므로, 안전망(테스트)을 먼저 깔아 두는 게 순서상 맞다.
- 감수한 트레이드오프: 이번에는 56줄 중 22줄만 옮겼다(아래 한계). 그래서 `Clock`만으로는 JVM 타임존 독립이 완성되지 않아, 옮기지 않은 코드를 위해 `main()`에서 기본 타임존을 한국으로 고정하는 보완을 함께 넣었다.

### 구현한 내용

1. `Clock` 빈: `Clock.system(ZoneId.of("Asia/Seoul"))`. ([ClockConfig.java](../../src/main/java/com/example/Petbulance_BE/global/config/clock/ClockConfig.java))
2. 시각을 읽던 곳을 `Clock`으로 교체했다.
   - `HospitalService` 4곳, `HospitalRepositoryCustomImpl` 2곳 (영업 중 판정, 다음 영업일, 매칭 검색)
   - `DashboardMetricRedisService` 5곳(일별 Redis 키), `DashBoardService`(키를 읽는 쪽. 쓰는 쪽과 날짜 기준이 같아야 해서 함께 변경)
   - `DailyLimitAspect`(일일 제한 키), `UserCleanUpScheduler`(30일 경과 판정)
3. 날짜와 시각을 따로 읽던 곳은 `LocalDateTime.now(clock)` **한 번**으로 스냅샷을 만들어 요일과 시각을 함께 뽑게 했다. 자정 경계에서 서로 다른 시점이 섞이지 않는다.
4. `UserCleanUpScheduler`의 크론에 `zone = "Asia/Seoul"`을 명시했다. 크론은 JVM 타임존으로 해석되기 때문이다.
5. `main()`에서 `TimeZone.setDefault(Asia/Seoul)`을 호출한다. 아직 `Clock`을 거치지 않는 코드(엔티티 타임스탬프, 제재 만료 등)가 `-Duser.timezone` 없이도 한국 시간을 쓰게 하는 보완이다. 운영은 같은 값을 이미 플래그로 주고 있어 동작이 바뀌지 않는다.
6. 단위 테스트 5개. ([HospitalServiceClockTest.java](../../src/test/java/com/example/Petbulance_BE/domain/hospital/service/HospitalServiceClockTest.java))
   - 월요일 14:00(KST) → 영업 중, 영업시간 문자열
   - 월요일 23:00(KST) → 닫힘, 다음 영업일(화요일) 시간 표시
   - JVM 기본 타임존을 UTC로 바꿔도, UTC로는 일요일 16:30인 순간이 한국 기준 월요일 01:30으로 전달됨
   - JVM 기본 타임존을 로스앤젤레스로 바꿔도 영업 중 판정이 같음
   - 서비스 `Clock`의 타임존이 `Asia/Seoul`

### 시행착오

- 테스트가 정말 회귀를 잡는지 확인하려고, `HospitalService`의 `now(clock)` 4곳을 일부러 `now()`로 되돌려 봤다(변이 검증). 처음에는 5개 중 3개만 실패했다. "월요일 23:00 닫힘" 테스트가 우연히 통과하고 있었다. 월·화 영업시간을 둘 다 09:00~18:00으로 만들어서, 실제 시각이 어느 요일이든 다음 영업일 문자열이 똑같이 나왔기 때문이다.
- 요일마다 영업시간을 다르게(월 09:00~18:00, 화 10:00~19:00) 고치고 다시 검증하니 4개가 실패했다. 나머지 1개는 `ClockConfig`의 타임존만 검사해서 서비스 코드를 되돌려도 영향받지 않는 테스트다.
- 대시보드는 쓰는 쪽(`DashboardMetricRedisService`)만 바꾸면 읽는 쪽(`DashBoardService`)과 날짜 기준이 갈라질 수 있어, 읽는 쪽도 같은 `Clock`을 쓰도록 같이 바꿨다.
- 마지막에 변이 검증용으로 되돌렸던 파일을 복원한 뒤, 백업과 `cmp`로 바이트가 같은지 확인하고 전체 테스트를 다시 돌렸다.

## R — Result (결과)

### 측정

**측정 대상**

| 지표 | 정의 | 도구 |
|---|---|---|
| 단위 테스트 수 | `./gradlew test`의 JUnit XML 합계 | Gradle, JUnit Platform |
| 병원 서비스 대상 단위 테스트 수 | `domain/hospital/service` 아래 테스트 개수 | 파일 확인 |
| 직접 `now()` 호출 줄 수 | `src/main/java`에서 `now()` 문자열이 있는 줄 수 | grep |
| 변이 검증 | `HospitalService`의 `now(clock)` 4곳을 `now()`로 되돌렸을 때 실패하는 테스트 수 | `./gradlew test --tests '*HospitalServiceClockTest'` |

**측정 환경**

[STAR 001](001-ci-unit-test-baseline.md)과 같다. Windows 11(10.0.26300), Oracle JDK 17.0.12+8, Spring Boot 3.5.6, Gradle 8.14.3(`--no-daemon`), 외부 환경(DB·Redis·S3·`application.yml`) 없음. 측정 일시 2026-12-15. 전: `develop` HEAD `1f1ebc1` / 후: 브랜치 `chore/phase0-test-foundation`의 작업 트리(미커밋). 각 1회 실행.

**결과**

| 지표 | 전 | 후 |
|---|---|---|
| 기본 `test`의 테스트 수 / 실패 | 22 / 0 (001 완료 시점) | 27 / 0 |
| 병원 서비스 단위 테스트 | 0 | 5 |
| `now()`가 들어간 줄 (JPQL 1줄 포함) | 57줄, 31개 파일 | 35줄, 25개 파일 |
| 변이 검증(되돌렸을 때 실패한 테스트) | 해당 없음 | 4 / 5 (복원 후 27개 전부 통과) |

표의 `now()` 줄 수는 grep 기준이라 주석이나 문자열 안의 `now()`도 센다. 이번 작업으로 22줄이 `Clock` 경유로 바뀌었다(57 → 35). "전"은 `git grep ... HEAD`, "후"는 작업 트리에서 센 값이다.

**재현 방법**

```
./gradlew test --no-daemon --console=plain
# 변이 검증: HospitalService의 LocalDateTime.now(clock) 4곳을 LocalDateTime.now()로 바꾸고
./gradlew test --tests '*HospitalServiceClockTest' --no-daemon --console=plain
# 직접 호출 줄 수
grep -rh "now()" src/main/java --include=*.java | wc -l
```

### 정성적 결과

- 영업 중 판정을 "월요일 14:00", "월요일 23:00"처럼 시각을 지정해서 테스트할 수 있게 됐다. 1단계에서 영업시간 로직을 도메인 객체로 합칠 때 쓸 안전망이 생겼다.
- 대시보드 일별 키의 쓰기와 읽기가 같은 시계를 쓴다.
- 다른 환경(UTC로 도는 컨테이너, 개발자 PC)으로 옮겨도 이 코드들은 한국 날짜 기준으로 판단한다. (아래 한계: 모든 코드가 그런 것은 아니다.)

### 한계와 아쉬운 점

- **전체의 일부만 옮겼다.** 아직 34줄이 `now()`를 직접 부른다. 엔티티 생성·수정 시각, 제재 만료 판정(`CommunitySanctionService`, `UserRepositoryCustomImpl`, `Users`), `HistoryService`, `PostService` 등이다. 이들은 `main()`의 기본 타임존 고정에 기댄다. 이 고정은 JVM 전역 상태이며 단위 테스트로 확인하지 못했다. (`main()`을 실행해야 하는데 지금 환경에서는 앱이 뜨지 않는다.)
- **Spring 컨텍스트 기동을 확인하지 못했다.** 로컬에 `application.yml`이 없어 앱이 뜨지 않는다. `Clock` 빈이 `global.config.clock`에 있어 컴포넌트 스캔 범위 안이고 컴파일과 단위 테스트는 통과했지만, 실제로 주입되는지는 첫 기동(CI 통합 테스트나 스테이징)에서 확인해야 한다.
- 변경한 7개 클래스 중 단위 테스트가 있는 것은 `HospitalService`뿐이다. `HospitalRepositoryCustomImpl`(QueryDSL), `DashboardMetricRedisService`, `DashBoardService`, `DailyLimitAspect`, `UserCleanUpScheduler`는 컴파일과 기존 테스트 통과만 확인했다.
- 이번 작업은 **시간을 읽는 곳만** 바꿨다. 영업 중 판정 로직의 결함은 그대로다. 시작·종료 경계 시각이 "닫힘"으로 처리되고(`isAfter`/`isBefore`), 자정을 넘기는 영업이 처리되지 않으며, 영업 중인데 시간이 null이면 NPE 가능성이 있고, 같은 판정이 세 곳에 중복돼 있다. 1단계의 영업시간 도메인 객체에서 다룬다. 실제로 틀린 결과가 나오는지는 이번에 확인하지 않았다.
- 운영 `deploy.yml`의 `-Duser.timezone` 플래그는 그대로다. 인프라 작업을 보류했기 때문이다.
- 운영에서 시간대 불일치로 문제가 발생한 사례를 확인한 것이 아니다. 이 작업은 "발생한 장애를 고쳤다"가 아니라 "환경 의존을 없애고 테스트 가능하게 만들었다"이다.

---

## 면접 예상 질문

1. 왜 `Clock`을 주입했나요? 정적 유틸이나 정적 모킹과 무엇이 다른가요?
2. `Clock`을 쓰는데 `main()`에서 `TimeZone.setDefault`도 호출한 이유는 무엇인가요? 둘의 역할이 어떻게 다른가요?
3. 변이 검증은 무엇이고, 처음 3개만 실패했을 때 무엇을 발견했나요?
4. 56줄 중 22줄만 옮긴 이유는 무엇이고, 나머지는 어떻게 하실 건가요?
5. 이 작업으로 어떤 버그를 고쳤나요? (고치지 않았다. 구조를 바꿨다. 영업 중 판정의 결함은 다음 단계 작업이다.)

## 자소서 문장 초안

병원 검색의 "영업 중" 판정이 시스템 시계와 JVM 타임존 플래그에 직접 의존해 단위 테스트가 하나도 없는 상태였습니다. `Clock`을 주입하는 구조로 바꾸고 날짜·시각을 한 번의 스냅샷에서 얻도록 정리해, 시각을 고정한 단위 테스트 5개를 추가했습니다. 주입 코드를 일부러 되돌려 테스트가 실제로 실패하는지 확인했고, 처음에는 요일별 영업시간이 같아 테스트 하나가 우연히 통과한다는 것을 발견해 보완했습니다. 이후 영업시간 로직을 정리할 때 이 테스트를 안전망으로 사용할 계획입니다.
