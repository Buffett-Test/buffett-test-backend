# buffett-test-backend

Spring Boot 서비스 (Gradle 멀티모듈, Java 21). 설계 문서는 `buffett-test-architecture` 저장소.

| 모듈 | 포트 | DB 스키마 | 담당 |
| --- | --- | --- | --- |
| `data-service` | 8081 | `data` | 팀원 A |
| `evaluation-service` | 8082 | `evaluation` | 팀원 B |
| `notification-service` | 8083 | `notification` | 팀원 B |
| `gateway` | 8080 | 없음 | 팀원 A |

DB는 PostgreSQL 하나에 서비스별 스키마. 테이블은 각 모듈의 `src/main/resources/db/migration`(Flyway)에 둔다.

## 전체 실행

세 저장소를 같은 폴더에 나란히 받는다.

```
buffett-test-backend/  buffett-test-processor/  buffett-test-frontend/
```

```bash
cp .env.example .env   # POSTGRES_PASSWORD 등을 채운다
docker compose up --build
```

웹 http://localhost:3000 · Gateway http://localhost:8080 · 상태 확인 `/actuator/health`

## 모듈 하나만 실행

```bash
docker compose up -d postgres
DB_PASSWORD=... ./gradlew :data-service:bootRun
```

## 흐름 확인 (M1)

고정 스냅샷 `SN-fixture-005930`이 데이터 서비스에 들어 있다. compose로 띄운 뒤:

```bash
curl localhost:8081/v1/snapshots/SN-fixture-005930
curl -X POST localhost:8082/v1/smoke/small/SN-fixture-005930
```

두 번째 호출은 평가 서비스 → 데이터 서비스(스냅샷 조회) → AI 워커(가짜 Small 평가)를 거쳐 결과를 돌려준다. 평가 서비스 본체(B02)가 생기면 `/v1/smoke` 경로는 지운다.

게이트웨이는 데이터 서비스의 `/v1/public/**`만 `/api/data/`로, 평가 서비스의 리포트 조회 `/v1/reports/**`만 `/api/evaluation/`으로 연다. 관리자 API, 시세가 든 내부 API(`/v1/elements`, `/v1/snapshots` 등), 평가 서비스의 스모크 경로는 로컬에서 8081·8082로 직접 부른다(결정 기록 31절).

## 구성종목 갱신 (6·12월 정기 변경 때)

`.env`에 `KRX_API_KEY`가 있어야 한다. `baseDate`는 시가총액을 볼 거래일, `startDate`는 적용 시작일.

```bash
curl -X POST "localhost:8081/admin/constituents/refresh?baseDate=20261208&startDate=2026-12-11"
curl "localhost:8081/v1/constituents?date=2026-12-11"
```

시가총액 상위 근사(코스피 200·코스닥 150, 기존 종목은 크기의 10% 완충 폭 안이면 유지). 편출 종목은 `end_date`만 채운다. `/admin` 경로는 관리자 OAuth(A07) 전까지 인증이 없다.

## OpenDART 원본 수집 (A01-02)

`.env`에 `DART_API_KEY`가 있어야 한다. 고유번호는 처음 한 번(그 뒤로는 신규 상장이 있을 때) 넣는다.

```bash
curl -X POST localhost:8081/admin/dart/corp-codes/refresh
curl -X POST "localhost:8081/admin/dart/collect?stockCode=005930&baseDate=20261210"
```

기준일까지 제출된 정기보고서를 `dart_report`에 접수번호와 함께 남기고, 재무제표 전체(최신·사업보고서·직전 분기)와 ③⑨⑫⑮ 구조화 API 응답은 `dart_raw`, 원문 ZIP은 `dart_document`에 저장한다. 다시 부르면 공시 목록만 새로 받는다. 같은 기간에 정정본이 새로 보이면 그 기간 응답을 지우고 다시 받는다. 연결 재무가 없으면 별도(`fs_div`)를 쓴다. 12월 결산 기업만 지원한다.

## 구조화 요소 (A01-03)

수집(A01-02) 뒤 기업·기준일별로 ①③⑨⑫⑮ 절을 스냅샷 스키마 형태로 만든다. 스냅샷 조립(A03)이 이 결과를 쓴다.

```bash
curl "localhost:8081/v1/elements?stockCode=005930&baseDate=20261208"
```

- ① 최신이 분기·반기면 올해 누계, 최근 분기 단독(현금흐름·capex는 직전 분기 누계를 뺌), 전년 동기 누계, 최근 2개 사업연도. 최신이 사업보고서면 3개 사업연도
- ③ 배당 총액은 백만원 → 원, 배당성향·수익률은 소수. 회사채 잔액은 합계 행
- ⑮ 보유 수량은 KRX 상장주식수와 공시 지분율로 단위를 검산한다(주 또는 천 주). 맞지 않으면 `shares`는 null, 공시 값은 `sharesReported`
- 원문에서만 나오는 값(미상환 CB·BW, 내부회계 의견, 대주주 거래)과 보유지분 시가는 아직 null

## 원문 발췌 (A01-04)

`/v1/elements` 응답의 `excerpts`에 서술 요소(②④⑤⑥⑦⑧⑩⑪⑬⑭)와 ③ 전환사채·⑨ 내부회계 의견·⑫ 대주주 거래의 원문 발췌를 넣는다. 요약은 하지 않는다(ReportSummarizer가 이 발췌로 만든다).

- `locations`는 실제로 읽은 원문 절 제목, `sourceIds`는 그 정기보고서, `truncated`는 분량 상한에서 잘렸는지
- `presence`: 절이 없거나 규칙에 맞는 문장이 없으면 `NOT_FOUND`(없다는 뜻은 아님), 절 본문이 "해당사항 없음"뿐이면 `NONE`, 비교할 직전 보고서가 없으면(⑦) `NOT_APPLICABLE`
- 분기 보고서 본문에는 주석이 비어 있어 부문 손익 표(②)는 사업·반기보고서에서만 나온다
