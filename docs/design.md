# Petbulance-BE 고도화 설계

- 작성일: 2026-12-15
- 상태: 초안. 팀 합의 전이며, 확정되지 않은 것은 "미결정"으로 표시했다.
- 근거 범위: 코드는 import, 엔티티 연관관계, 주요 서비스 파일을 읽은 것이다. 런타임 호출 빈도나 운영 지표는 측정하지 않았다.

## 1. 목적과 KPI

병원 데이터를 안정적으로 수집·제공하고, 모든 개선을 전후 수치로 남긴다.

| 분류 | KPI (측정 항목) |
|---|---|
| 성능 | 검색·상세 API p95/p99, 요청당 쿼리 수, 캐시 히트율 |
| 안정성 | 외부 API 장애 시 에러율과 응답시간, 알림 발송 성공률, DLQ 건수 |
| 데이터 품질 | 병원 데이터 커버리지, 신선도(마지막 갱신 후 경과일), 수집 성공률, 중복률 |
| 프로세스 | PR 테스트 통과율, 배포 소요시간, 롤백 가능 여부 |
| 관측성 | traceId로 요청 추적 가능 여부, 장애 복구 시간(MTTR) |

## 2. 현재 상태

### 구조와 인프라

- Java 17, Spring Boot 3.5.6, Gradle 단일 모듈. 메인 소스 428개, 테스트 파일 14개.
- 도메인 패키지가 `domain/*`로 나뉘어 있지만 하나의 배포 단위다.
- 인프라: EC2 1대, 컨테이너 메모리 1GB(`-Xmx750m`), 같은 호스트의 Redis, nginx 전환 방식 블루/그린(SSH 스크립트).
- CI/CD ([deploy.yml](../.github/workflows/deploy.yml)): 테스트 없이 빌드(`-x test`), 이미지 태그는 `latest`뿐, `application.yml`과 Firebase 키 파일을 secrets로 생성해 이미지에 포함.

### 확인한 문제

| 영역 | 문제 | 위치 |
|---|---|---|
| 검색 성능 | 리뷰 수·평점이 행마다 도는 상관 서브쿼리 | [HospitalRepositoryCustomImpl.java:223-229](../src/main/java/com/example/Petbulance_BE/domain/hospital/repository/HospitalRepositoryCustomImpl.java#L223-L229) |
| 검색 성능 | `LIKE %q%`, `REPLACE(address)` LIKE는 인덱스를 못 탄다 | 같은 파일 L243-261 |
| 검색 성능 | 거리 정렬이 전체 행 대상. 거리 계산식이 3종 혼재(ST_Distance_Sphere, acos, Lucene SloppyMath). `lat/lng`와 `location` 이중 저장 | 같은 파일 L277-281, L482-500, [Hospital.java:43-48](../src/main/java/com/example/Petbulance_BE/domain/hospital/entity/Hospital.java#L43-L48) |
| 상세 조회 | 리뷰 엔티티 전체를 로딩해 평균·개수 계산, 의미 없는 `supplyAsync` | [HospitalService.java:266](../src/main/java/com/example/Petbulance_BE/domain/hospital/service/HospitalService.java#L266), L274-299 |
| 정확성(추정) | 검색 SELECT의 `distanceMeters`가 상수 0.0인데 이 값으로 거리 커서를 만든다. 코드 흐름상 2페이지부터 틀어질 가능성이 크다. 실행으로 확인하지는 않았다 | [HospitalRepositoryCustomImpl.java:81](../src/main/java/com/example/Petbulance_BE/domain/hospital/repository/HospitalRepositoryCustomImpl.java#L81), [HospitalService.java:230](../src/main/java/com/example/Petbulance_BE/domain/hospital/service/HospitalService.java#L230) |
| 정확성 | 상세 쿼리에 평점 4.8, 리뷰 수 234 하드코딩 | HospitalRepositoryCustomImpl.java:667-668 |
| 정확성 | "영업 중" 판정이 4곳에 중복되고 규칙이 다르다(자정 넘김, 휴게시간). 검색 경로는 openTime이 null이면 NPE 가능 | HospitalService.java:89-132 외 |
| 안정성 | 조회수 백업이 Redis `KEYS` + 비원자적 get/delete | [PostViewCountBackupScheduler.java:23](../src/main/java/com/example/Petbulance_BE/domain/post/service/PostViewCountBackupScheduler.java#L23) |
| 안정성 | FCM을 요청 스레드에서 동기 발송, `catch` 비어 있음 | [FcmService.java](../src/main/java/com/example/Petbulance_BE/global/firebase/FcmService.java), [PostCommentService.java:98-131](../src/main/java/com/example/Petbulance_BE/domain/comment/service/PostCommentService.java#L98-L131) |
| 안정성 | WebClient에 타임아웃 설정이 없고, Gemini 호출 중 영수증 경로에는 재시도도 없다. 서킷브레이커 없음 | [WebClientConfig.java:15-20](../src/main/java/com/example/Petbulance_BE/global/config/webClient/WebClientConfig.java#L15-L20), [ReviewService.java:201-208](../src/main/java/com/example/Petbulance_BE/domain/review/service/ReviewService.java#L201-L208) |
| 테스트 | CI에서 테스트 미실행. H2로는 공간 쿼리를 검증할 수 없다 | deploy.yml |
| 운영 | 배포 헬스체크(`/app/health`)가 `TestController`에 있고 고정 문자열과 설정값만 반환한다. DB·Redis 상태를 보지 않아서, DB가 죽어도 헬스체크는 통과해 블루/그린 전환이 진행된다 | [TestController.java:24-27](../src/main/java/com/example/Petbulance_BE/domain/test/controller/TestController.java#L24-L27), deploy.yml |
| 정리 대상(낮음) | dummy 초기화 코드는 `local`/`dev` 프로필에 묶여 있거나 `@Component`가 주석 처리되어 운영에서 실행되지 않는다. 위험이 아니라 정리 대상일 뿐이다 | `domain/*/dummy` |
| 테스트 | 테스트 14개 파일 중 `@SpringBootTest` 10개가 실제 DB·S3·Redis와 `application-test.properties`(gitignore)에 의존한다. 일부는 JWT·S3 URL을 출력하는 수동 도구에 가깝다 | `src/test`, `.gitignore` |

## 3. 설계 원칙

1. 전면 MSA가 아니라 **모듈러 모노리스로 정리한 뒤, 분리할 이유가 분명한 것만 분리**한다.
2. 기술마다 **도입 이유, 대안, 전후 수치**를 설명할 수 있어야 한다. 이유 없는 도입은 하지 않는다.
3. 작업은 측정으로 시작한다. 개선 전 기준선이 없으면 개선을 증명할 수 없다.
4. 각 구현은 `docs/star/`에 STAR 문서로 남긴다(14절).
5. 클라우드는 AWS에서 **GCP로 이전**한다(사용자 결정). 클라우드 이전과 아키텍처 분리를 동시에 하면 장애 원인을 가르기 어려우므로, **모놀리스를 먼저 옮기고** 분리는 GCP 위에서 한다.

## 4. 결합도 분석 (분리 범위의 근거)

도메인 패키지 간 import 수(자기 자신 제외)로 센 결과이며, 런타임 호출 빈도와는 다르다.

- **`Users`가 허브**: 최소 15개 엔티티(Post, PostComment, PostLike, Notification, Report, Inquiry, Qna, Notice, UserReview, Device 등)가 `Users`를 FK로 직접 참조한다. 엔티티 연관관계 조회 결과가 일부 잘려 실제로는 더 많을 수 있다.
- **순환 의존이 심한 덩어리**:

| 관계 | import 수 |
|---|---|
| comment → post / post → comment | 15 / 5 |
| post → notification / notification → post | 4 / 5 |
| report → notification, comment, post | 6, 4, 3 |
| review → hospital / hospital → review | 6 / 2 |

- **병원은 비교적 깨끗한 경계**: 병원 쪽 접점은 review, recent, admin, dashboard 네 곳이다.

결론: user, post, comment, report, notification, notice, qna, inquiry, admin 등은 **`core` 하나로 유지**한다. 이 덩어리를 서비스로 나누면 모든 요청이 네트워크를 건너고 FK 15개 이상을 ID 참조로 바꿔야 해서 분산된 모놀리스가 된다.

## 5. 목표 아키텍처

```
 App/Admin ─▶ 로드밸런서 ─▶ core-api (Cloud Run: user/post/comment/...)
                        │ 이벤트(아웃박스)             │ 동기 호출
                        ▼                              ▼ (타임아웃 + 서킷브레이커 + 캐시)
                 Pub/Sub (+DLQ)                hospital-api (Cloud SQL: 병원 스키마)
                   │         │                         ▲
         push-worker     ocr-worker                    │ upsert + HospitalUpserted
         (FCM, 상태 없음)  (Gemini)           hospital-ingest (Cloud Run Job)
                                                  └ MongoDB Atlas: raw / staging
```

### 모듈 구조 (Gradle 멀티모듈 모노레포)

```
common/            기술 공통만: 응답 포맷, 예외, JWT 필터, 이벤트 계약
hospital-contract/ HospitalClient 인터페이스 + DTO (core는 이것만 의존)
hospital/          병원 도메인 라이브러리 (entity, repo, 영업시간, 검색)
hospital-api/      bootJar: 병원 조회·관리 API
hospital-ingest/   bootJar: 수집 배치 (hospital 라이브러리 재사용)
core-api/          bootJar: 병원을 제외한 나머지 전부
push-worker/       bootJar: Pub/Sub → FCM
```

- `hospital-api`와 `hospital-ingest`는 같은 바운디드 컨텍스트라 **배포 단위는 둘이어도 스키마는 하나를 공유**한다.
- `common`에는 도메인 로직을 넣지 않는다. 넣으면 공유 라이브러리가 서비스 간 결합을 되살린다.

## 6. 병원 분리 상세

끊어야 할 8곳:

| # | 위치 | 조치 |
|---|---|---|
| 1 | [Hospital.java:62-64](../src/main/java/com/example/Petbulance_BE/domain/hospital/entity/Hospital.java#L62-L64) `userReviews` OneToMany | 제거. 평점·리뷰 수는 `hospital_review_stat` 집계 테이블로 대체 |
| 2 | [UserReview.java:34-36](../src/main/java/com/example/Petbulance_BE/domain/review/entity/UserReview.java#L34-L36) `Hospital` ManyToOne | `Long hospitalId`로 변경. 컬럼명이 `hospital_id` 그대로라 스키마 변경 없음 |
| 3 | [ReviewRepositoryCustomImpl.java:28](../src/main/java/com/example/Petbulance_BE/domain/review/repository/ReviewRepositoryCustomImpl.java#L28) `QHospital` | 리뷰 쿼리가 병원 컬럼에 어떻게 의존하는지 **먼저 확인 필요**. 병원명 스냅샷 컬럼 또는 ID 배치 조회로 대체 |
| 4 | [ReviewService.java](../src/main/java/com/example/Petbulance_BE/domain/review/service/ReviewService.java) 148, 260, 438, 707, 755행의 `HospitalJpaRepository` 직접 호출 5곳 | `HospitalClient` 포트로 교체 |
| 5 | `UserReviewSearchDto`가 hospital 패키지에 있음 | review 패키지로 이동해 순환 제거 |
| 6 | [HistoryService.java:107](../src/main/java/com/example/Petbulance_BE/domain/recent/service/HistoryService.java#L107) | `History`가 이미 병원 ID·이름 스냅샷을 가짐. 존재 확인만 `HospitalClient`로 |
| 7 | `HospitalHistory.users` FK | `actorUserId` + 닉네임 스냅샷 |
| 8 | `hospital → dashboard` 검색 카운터 | 이벤트 또는 Micrometer 카운터 |

### 분리 레시피 (한 번에 하나씩)

1. **포트화**: 경계를 인터페이스로 만들고 로컬 구현으로 전환한다. 배포는 그대로이고 테스트로 동작이 같음을 확인한다.
2. **Gradle 모듈로 이동**: jar는 하나. 경계를 넘는 import가 컴파일 에러가 된다.
3. **배포 단위 분리**: 별도 bootJar와 Dockerfile. 포트 구현체를 HTTP 클라이언트로 교체하고, 설정 플래그로 로컬/원격을 전환한다. 처음엔 응답만 비교하는 섀도우 호출로 검증하며, 롤백은 플래그 한 줄이다.
4. **DB 분리**: 같은 인스턴스에서 스키마를 먼저 나누고 DB 계정 권한으로 교차 접근을 막는다. 이후 FK를 제거하는 Flyway 마이그레이션을 적용하고, 필요할 때만 인스턴스를 나눈다.
5. **정리**: 로컬 구현체 삭제.

### 푸시 워커

- 호출 지점: `fcmService.sendPushNotification` 5개 파일, 8곳.
- 상태 없음: core가 메시지에 FCM 토큰을 담아 보내고, 워커는 발송만 한다. 토큰 만료 응답이 오면 `TokenInvalid` 이벤트를 돌려보내 core가 `Device`를 정리한다.
- 알림 목록(`Notification`)과 `Device`는 core에 남는다.

### OCR 워커

- `receiptExtractProcess`([ReviewService.java:110](../src/main/java/com/example/Petbulance_BE/domain/review/service/ReviewService.java#L110))를 작업 ID + 상태 조회 방식으로 바꾼다.
- 병원 매칭에 `HospitalClient`가 필요해서 병원 분리 이후에 한다.

## 7. 데이터 설계

### 저장소별 역할

| 저장소 | 역할 | 비고 |
|---|---|---|
| MySQL | 병원 마스터(canonical), core의 모든 관계형 데이터 | 병원은 별도 스키마로 분리 |
| MongoDB | 수집 raw/staging, 크롤링 실행 로그 | 병원 마스터와 사용자·게시글·리뷰는 두지 않는다 |
| Redis | 캐시, 조회수, 분산 락, 일일 제한 | 현재 EC2 호스트에 설치. GCP에서는 Memorystore for Redis |
| 검색 읽기 모델 | 미결정 | 1단계 실측 후 필요할 때만 도입 |

### 영업시간 모델

- 영업 구간을 **주 단위 분(minute-of-week)** 구간으로 저장하고, 자정을 넘기는 구간은 둘로 쪼갠다. 예: `[{"s":600,"e":1080}, {"s":1980,"e":2520}]`.
- "지금 영업 중"은 현재 분이 구간 안에 있는지만 본다. 판정 로직을 도메인 객체 하나로 모으고, `Clock`을 주입해 테스트한다.

### 평점·리뷰 수

- `hospital_review_stat(hospital_id, review_count, rating_sum)`을 두고 리뷰 작성·수정·삭제 이벤트로 갱신한다. 상세·검색은 이 테이블만 읽는다.

### 검색 쿼리 개선 방향

- 바운딩 박스로 후보를 먼저 줄이고 공간 인덱스를 쓴 뒤 거리 정렬한다. 거리 계산식은 하나로 통일하고 `lat/lng` 이중 저장을 정리한다.
- 병원명 부분 검색은 MySQL FULLTEXT ngram, OpenSearch, Atlas Search 중에서 실측으로 고른다(미결정).

### Mongo raw 문서 예시

```json
{
  "source": "...", "sourceId": "...",
  "fetchedAt": "...", "payloadHash": "...",
  "payload": { "...수집원 원본 그대로..." },
  "normalized": { "name": "...", "address": "...", "phone": "...", "location": {"type":"Point","coordinates":[0,0]} },
  "matchedHospitalId": 0,
  "status": "NEW | CHANGED | UNCHANGED | CLOSED"
}
```
`(source, sourceId)`에 유니크 인덱스를 걸어 멱등 upsert를 보장한다.

## 8. 병원 수집 파이프라인

1. **수집원**: 공식 API를 먼저 쓴다. 공공데이터포털/지방행정인허가의 동물병원 인허가 데이터, 카카오·네이버 Local API가 후보이며 **정확한 데이터셋과 약관은 확인 필요**하다. 지도 화면 스크래핑은 약관상 위험하므로 피하고, 크롤링은 공개 페이지에 한정해 robots.txt를 지킨다.
2. **저장 단계**: `raw`(원본 + 수집 시각 + 해시) → `staging`(정규화) → `canonical`(MySQL).
3. **정제**: 주소 표준화, 전화번호 정규화, 지오코딩, 중복 병합(이름 + 주소 + 좌표 거리 + 전화번호).
4. **멱등 upsert + 변경 감지**: 해시가 같으면 건너뛰고, 다르면 diff를 `HospitalHistory`에 남긴다. 폐업은 삭제 대신 상태값으로 처리한다.
5. **관리자 수정 보호**: 필드 단위 출처 기록과 잠금. 이게 없으면 크롤러가 관리자 수정값을 덮어쓴다.
6. **실행**: Spring Batch(청크, 재시작, skip/retry). 스케줄은 Cloud Scheduler가 Cloud Run Job을 실행한다.
7. **품질 지표**: 수집 성공률, 신선도, 필수 필드 충족률, 중복률을 Prometheus로 노출한다.

## 9. 서비스 간 통신, 정합성, 회복탄력성

| 영역 | 선택 | 근거 |
|---|---|---|
| 동기 호출 | Spring HTTP Interface(`@HttpExchange`) + `RestClient` | Feign 없이 기본 기능으로 충분 |
| 장애 격리 | Resilience4j: 타임아웃, 재시도, 서킷브레이커, 벌크헤드, 레이트리미터 | 타임아웃이 먼저, 서킷브레이커는 그다음 |
| 비동기 | Cloud Pub/Sub(토픽 + 구독), 데드레터 토픽 | 관리형, 낮은 운영 부담, 이 규모에서 Kafka는 과함. 전달은 최소 한 번(at-least-once)이라 멱등 컨슈머가 필수. Spring 연동 라이브러리(Spring Cloud GCP 등)의 Boot 3.5 호환 버전은 확인 필요 |
| 정합성 | Transactional Outbox + 멱등 컨슈머(이벤트 ID로 중복 제거) | DB 커밋과 이벤트 발행의 불일치 방지 |
| 분산 트랜잭션 | Saga 오케스트레이터 없이 이벤트 코레오그래피 | 보상이 필요한 흐름이 거의 없다 |

### 적용 지점

| 대상 | 현재 | 적용 |
|---|---|---|
| Gemini, 지오코딩 | 타임아웃 없음, 재시도 일부만 | 타임아웃 + 서킷브레이커 + 벌크헤드. 서킷이 열리면 즉시 실패시켜 앱이 수동 입력으로 넘어가게 함 |
| FCM | 동기 발송, 예외 삼킴 | 1단계: `AFTER_COMMIT` + `@Async`, 3단계: Pub/Sub + 데드레터 |
| 리뷰 → 평점 집계 | 조회 때마다 계산 | `ReviewCreated` 등 이벤트로 `hospital_review_stat` 갱신 |
| core → hospital-api | 로컬 호출 | 타임아웃 + 서킷브레이커 + 캐시 |

### 주의

- 서킷브레이커만 있고 타임아웃이 없으면 스레드가 먼저 고갈된다.
- 멱등하지 않은 호출(POST)은 재시도하지 않는다.
- 이벤트 기반은 결과적 일관성을 만든다. 리뷰 작성 직후 평점 반영이 잠깐 늦을 수 있다.
- 같은 프로세스 안의 호출에는 서킷브레이커를 쓰지 않는다.

## 10. 인프라, CI/CD, 관측성, 보안

| 영역 | 선택 | 비고 |
|---|---|---|
| 실행 환경 | Cloud Run(서비스) + Cloud Run Jobs(배치), 외부 HTTPS 로드밸런서(경로 기반 라우팅) | 서버리스 컨테이너라 쿠버네티스 운영이 없다. 리전은 서울(asia-northeast3)을 우선하되 사용할 제품의 서울 리전 제공 여부는 확인 필요 |
| 배포 | Cloud Run 리비전 + 트래픽 분할(일부 트래픽 확인 후 전환) | 현재 SSH + nginx 스위칭을 대체. 롤백은 이전 리비전으로 트래픽을 되돌리는 것 |
| IaC | Terraform(google provider) | |
| 시크릿 | Secret Manager(Cloud Run에 환경변수·파일로 주입) | 현재 CI가 secrets로 설정 파일을 만들어 이미지에 굽는 방식을 대체 |
| 이미지 | Artifact Registry, 태그는 git SHA | 롤백 지점 확보 |
| CI/CD | GitHub Actions + 모듈별 path filter, PR에서 테스트 실행. GCP 인증은 Workload Identity Federation(OIDC)으로 장기 키를 두지 않는다 | `-x test` 제거. 현재 AWS 액세스 키를 secrets에 두는 방식을 대체 |
| 테스트 | Testcontainers(MySQL, Redis, Mongo) | 공간 쿼리 검증 |
| 스키마 | Flyway | 현재 build.gradle에 없음. DB 분리의 선결 조건 |
| 스케줄 | EC2 기간: ShedLock. Cloud Run 이후: Cloud Scheduler → Cloud Run Job 또는 인증된 HTTP 엔드포인트 | Cloud Run은 요청이 없으면 CPU가 제한되거나 인스턴스가 0으로 줄어서 앱 안의 `@Scheduled`를 신뢰할 수 없다. 외부 트리거로 옮기되 Cloud Scheduler도 최소 한 번 실행이므로 작업은 멱등해야 한다 |
| 관측성 | Micrometer Tracing + OpenTelemetry, Cloud Logging·Trace·Monitoring(Managed Service for Prometheus), JSON 로그 + traceId, Sentry 유지 | |
| 보안 | 서비스별 JWT 검증이 필요하면 비대칭키(RS256) + JWKS 검토. 내부 서비스는 VPC와 Cloud Run 인그레스 설정(내부 전용)으로 격리하고, 서비스 간 호출은 IAM 인증(OIDC 토큰) | 현재 서명 방식은 미확인 |

### GCP 이전의 코드·데이터 영향

코드의 AWS 결합은 두 파일과 설정에 몰려 있다. 아래는 직접 읽어 확인한 내용이다.

| 대상 | 현재 | GCP에서 |
|---|---|---|
| [S3Service.java](../src/main/java/com/example/Petbulance_BE/global/common/s3/S3Service.java) (147줄, 사용 파일 6개) | AWS SDK, 정적 액세스 키(`cloud.aws.credentials.*`), presigned PUT/GET, 객체 URL을 `https://{bucket}.s3.{region}.amazonaws.com/{key}`로 조립 | `ObjectStorage` 포트로 추상화하고 Cloud Storage 구현을 추가. 인증은 서비스 계정 기본 자격증명이라 키가 필요 없다. 서명 URL은 V4 |
| [LambdaService.java](../src/main/java/com/example/Petbulance_BE/global/common/s3/LambdaService.java) | S3 업로드 이벤트를 받아 이미지를 50%로 줄여 `{bucket}-resized`에 저장하고 원본을 삭제하는 **Lambda 핸들러가 앱 저장소 안에** 있고, `buildZip`으로 패키징된다 | Cloud Storage 이벤트(Eventarc 또는 Pub/Sub 알림) → Cloud Run 서비스로 재구현. 리사이즈 로직(ImageIO)은 재사용 가능 |
| FCM 서비스 계정 키 | JSON 파일을 이미지에 포함 | Cloud Run 서비스 계정의 기본 자격증명으로 대체 가능(검증 필요) |
| [build.gradle](../build.gradle) | `s3`, `s3control`, `s3outposts`, `aws-lambda-java-*`, `buildZip` | 이전 완료 후 제거. `s3control`은 [VersionType.java:5](../src/main/java/com/example/Petbulance_BE/domain/app/type/VersionType.java#L5)의 사용되지 않는 import 말고 쓰임이 없는지 확인 필요 |

**이미지 URL 이전이 가장 까다롭다.**

- DB에 이미지가 **절대 URL로 저장**된다. 예: [PostService.java:104](../src/main/java/com/example/Petbulance_BE/domain/post/service/PostService.java#L104)가 `PostImage`에 받은 URL을 그대로 저장한다. 프로필, 리뷰, 공지 등 다른 테이블은 아직 확인하지 못했다.
- `extractKeyFromUrl`은 `.com/` 뒤 전부를 키로 본다. S3 URL에서는 맞지만 Cloud Storage 기본 URL(`storage.googleapis.com/{bucket}/{key}`)에서는 `{bucket}/{key}`가 키로 잘못 추출된다. URL 규칙을 바꾸기 전에 이 함수부터 손봐야 한다.
- 방향: 클라우드 제공자와 무관한 **자체 도메인**(로드밸런서·CDN 뒤)으로 URL을 만들고, DB에는 **키만** 저장한다. 기존 URL은 일괄 변환한다. 구버전 앱이 이미 받아 둔 S3 URL은 이전 기간 동안 S3를 읽기 전용으로 남겨 둔다.
- 앱이 내려주는 URL이 원본 버킷인지 `-resized` 버킷인지는 설정(secrets)에 달려 있어 코드만으로는 알 수 없다. 확인 필요.

**Cloud Run 특성에서 오는 제약**

- 앱 안의 `@Scheduled`(조회수 백업, 탈퇴 회원 삭제)는 Cloud Scheduler로 옮겨야 한다. 위 스케줄 행 참고.
- Spring Boot는 기동이 느리다. 사용자 요청을 받는 서비스는 최소 인스턴스를 1 이상으로 두고, 콜드 스타트 p95를 측정한다.
- 인스턴스 수 × DB 커넥션 풀 크기가 Cloud SQL의 최대 연결 수를 넘으면 장애가 난다. 최대 인스턴스 수와 풀 크기를 함께 제한한다.

## 11. 로드맵

| 단계 | 기간 | 작업 | 남길 수치 |
|---|---|---|---|
| **0. 기반 정비** | 1주 | 테스트 현황 기준선(완료), PR CI에서 단위 테스트 실행(통합 테스트는 태그로 분리, 작성 완료·GitHub 첫 실행 전), `Clock` 주입, Testcontainers 하네스(Docker 필요), JSON 로그 + traceId. **보류(인프라·환경 의존):** 헬스체크를 Actuator(DB·Redis 포함)로 교체(배포 스크립트와 함께 손댄다), ShedLock(다중 인스턴스 전제), k6 기준선과 슬로우 쿼리 측정(측정 환경 확정 후), Flyway(운영 스키마 접근 후) | 개선 전 p95/p99, 커버리지 |
| **1. 모놀리스 개선** | 2~3주 | 검색 쿼리 최적화, `hospital_review_stat`, 영업시간 도메인 객체, 버그 수정(거리 커서, 하드코딩, NPE), 조회수 스케줄러 수정, Gemini·지오코딩 타임아웃 + 서킷브레이커, FCM `AFTER_COMMIT` + `@Async`, Spring Modulith, 6절의 8곳 끊기와 `HospitalClient` 포트화, Gradle 모듈 이동 | 검색 p95, 쿼리 수, 댓글 API p95, 외부 장애 시 에러율·응답시간 |
| **G. GCP 이전(모놀리스 그대로) — 보류** | 3~4주 | Terraform으로 프로젝트·VPC·Artifact Registry·Secret Manager·Workload Identity Federation 구성, Cloud SQL(MySQL)·Memorystore 구성과 데이터 이전(Database Migration Service), `ObjectStorage` 포트의 Cloud Storage 구현과 파일 이전(Storage Transfer Service)과 URL 변환, 이미지 리사이즈 서비스 재구현, 스케줄러를 Cloud Scheduler로 이전, 스테이징 병행 운영 후 DNS 전환, AWS 정리 | 배포 소요시간, 롤백 소요시간, 콜드 스타트 p95, 전환 중 에러율, 월 비용(전후) |
| **2. 수집·병원 분리** | 3~4주 | `hospital-ingest`, `hospital-api` 배포 분리, 스키마 분리, Mongo raw/staging, Spring Batch, 멱등 upsert, 관리자 수정 보호, 품질 지표 | 커버리지, 신선도, 수집 성공률, 중복률, 분리 전후 응답시간 |
| **3. 이벤트** | 2~3주 | 아웃박스 + Pub/Sub + 멱등 컨슈머 + 데드레터, `push-worker`, OCR 비동기화 | 알림 성공률, DLQ 건수 |
| **4. 선택·실측 기반** | 별도 | 검색 읽기 모델(Mongo vs OpenSearch vs MySQL FULLTEXT 실측 비교), OpenTelemetry 트레이싱(Cloud Trace) | 검색 p95, MTTR |

**현재 상태: 인프라 작업(G단계와 배포·환경 의존 항목)은 보류했다.** 당분간 클라우드와 무관한 코드 작업(0·1단계)만 진행하고, 2단계 이후는 G단계를 재개할 때 순서를 다시 정한다. 코드 작업 중 인프라에 걸치는 항목(`ObjectStorage` 포트, `extractKeyFromUrl` 수정 등)은 포트만 만들고 클라우드별 구현은 미룬다.

순서는 0 → 1 → G → 2 → 3 → 4를 권한다. 0~1단계는 클라우드와 무관한 코드 작업이라 AWS에서 먼저 끝낼 수 있고, G에서 모놀리스를 통째로 옮긴 뒤 분리(2~3단계)를 GCP 위에서 한다. **0단계에서 AWS 배포 스크립트(deploy.yml)를 개선하는 작업(이미지 SHA 태그 등)은 버려질 작업이라 하지 않는다.** 일정은 대략적인 추정이며 팀 인원과 병행 작업량에 따라 달라진다.

## 12. 결정 기록

| 결정 | 채택 | 대안 | 이유 |
|---|---|---|---|
| 아키텍처 | 모듈러 모노리스 + 부분 분리 | 전면 MSA | 결합도 분석(4절), 인프라 규모 |
| Mongo 범위 | raw/staging, 실행 로그 | 병원 마스터 전체 | 마스터는 관계형 정합성과 기존 JPA 코드가 있음 |
| 클라우드 | GCP | AWS 유지 | 사용자 결정. 이전 비용과 위험을 감수(13절) |
| 메시징 | Cloud Pub/Sub | Kafka, Redis Streams, RabbitMQ | 관리형, 데드레터 지원, 낮은 운영 부담 |
| 아웃박스 | 폴링 | Debezium CDC | 현 규모에선 폴링으로 충분 |
| 서비스 간 HTTP | HTTP Interface + RestClient | OpenFeign | 의존성 추가 없이 가능 |
| 배치 | Spring Batch | `@Scheduled` | 재시작·skip·retry 필요 |
| 모듈 경계 검증 | Spring Modulith | ArchUnit | 이벤트 발행 기록 기능까지 활용(버전별 지원 범위는 확인 필요) |
| 실행 환경 | Cloud Run | GKE Autopilot, GCE + compose | 쿠버네티스 운영 부담 회피. `@Scheduled` 불가와 콜드 스타트를 감수(예산·지연 확인 필요) |
| 인프라 작업 시점 | 보류(코드 작업 먼저) | 지금 G단계 착수 | 사용자 결정(2026-12-15). 0·1단계는 클라우드와 무관하게 진행 가능하고, 환경 정보(MySQL 위치, 이미지 URL 버킷, 월 비용)가 아직 없다 |

**일부러 쓰지 않는 것**: Kubernetes/Istio, Kafka, Eureka·Spring Cloud Config, Debezium, Saga 오케스트레이터. 서비스가 크게 늘거나 이벤트 재생이 필요해지면 재검토한다.

## 13. 리스크와 미결정

### 확인이 필요한 것

1. JWT 서명 방식(`JWTUtil` 미확인). 서비스별 검증 설계에 영향.
2. 리뷰 쿼리의 병원 컬럼 의존도(6절 3번). 병원 분리 난이도를 좌우한다.
3. 수집원 확정: 공공데이터 데이터셋, 카카오·네이버 Local API의 약관과 호출 한도.
4. 병원 관련 테이블의 실제 스키마와 FK 현황.
5. 현재 MySQL이 어디에 있는지(RDS인지 EC2인지). Database Migration Service 사용 가능 여부와 이전 방식이 달라진다.
6. 이미지 URL이 저장된 모든 테이블과 컬럼, 앱이 내려주는 URL의 버킷(원본/`-resized`), 구버전 앱 영향.
7. Cloud SQL이 지원하는 MySQL 버전과 운영 버전의 일치 여부, Spring Boot 3.5와 호환되는 GCP 연동 라이브러리 버전.

### 결정이 필요한 것

1. **팀 합의**: 팀 프로젝트라 모듈 구조와 배포 구조 변경, 그리고 클라우드를 AWS에서 GCP로 바꾸는 것은 팀원과 합의가 필요하다. 현재 AWS 리소스의 소유와 비용 부담 주체도 확인해야 한다.
2. **인프라 예산**: Cloud SQL, Memorystore, 로드밸런서, 관리형 Mongo는 사용량과 무관한 월 고정비가 있고, Cloud Run 최소 인스턴스도 비용이 든다. 현재 단일 EC2보다 늘 가능성이 크다. 현재 AWS 월 비용을 몰라서 비교하지 못했다.
3. **병원 서비스 호출 지연 대응**: 캐시 먼저, 필요하면 병원 ID·이름 복제 테이블을 이벤트로 동기화한다. 실측으로 결정.
4. **검색 읽기 모델**: 1단계 실측 후 필요할 때만 도입한다.
5. **`docs/star/`를 저장소에 커밋할지**. 자소서용 내용이 팀원이나 공개 저장소에 보일 수 있다.

### 리스크

- 클라우드 이전과 아키텍처 변경을 동시에 하면 장애 원인을 분리하기 어렵다. 모놀리스를 먼저 옮긴다.
- 이미지 URL 일괄 변환에서 누락되면 이미지가 깨진다. 변환 전후 건수 대조와 병행 운영 기간이 필요하다.
- 크롤링 약관·법적 위험: 공식 API 우선. 법률 검토는 별도로 필요하다.
- 병원 호출이 네트워크로 바뀌면서 리뷰 저장 지연 증가.
- 이벤트 기반 도입으로 결과적 일관성에 대한 UI 대응 필요.
- 측정 환경이 정해지지 않으면 전후 비교가 무의미해진다(`docs/measurement-env.md`).

## 14. 문서화 규칙

- 구현 1건당 `docs/star/NNN-slug.md`에 STAR 문서를 쓴다. 템플릿은 `docs/_templates/star-template.md`.
- 대안은 채택하지 않은 것까지 최소 2개, 선택 이유와 트레이드오프를 적는다.
- 수치는 실제로 측정한 것만 쓰고, 측정하지 않았으면 `미측정`이라고 쓴다.
- 측정했다면 지표 정의, 도구, 환경(하드웨어, OS, JDK, DB 버전, 데이터 규모, 부하 조건, 워밍업, 반복, 측정 커밋)과 재현 방법을 함께 적는다.
- 자세한 규칙은 [README.md](README.md) 참고.
