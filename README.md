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
curl localhost:8080/api/data/v1/snapshots/SN-fixture-005930
curl -X POST localhost:8080/api/evaluation/v1/smoke/small/SN-fixture-005930
```

두 번째 호출은 게이트웨이 → 평가 서비스 → 데이터 서비스(스냅샷 조회) → AI 워커(가짜 Small 평가)를 거쳐 결과를 돌려준다. 평가 서비스 본체(B02)가 생기면 `/v1/smoke` 경로는 지운다.
