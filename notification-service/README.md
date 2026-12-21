# 알림 서비스

대상은 개발 일정 체크리스트의 B04다. 기준은 architecture 결정 기록 30절(PR #26, 2026-12-11 팀원 B 확정)과 examples §3이다. 평가 서비스가 넘긴 게시 요청을 텔레그램 채널에 한 번 게시하고, 그 결과와 관리자 알림을 맡는다.

## API (내부망 전용)

Gateway는 이 경로를 라우팅하지 않는다. 홈 서버에서 8083을 밖에 열지 않는다. 별도 인증은 없다.

| 요청 | 응답 |
| --- | --- |
| `POST /v1/publications` | `202 {"selectionId", "status"}`. 같은 `selectionId`에 같은 본문(JSON 값 비교)이면 새로 게시하지 않고 기존 상태를 돌려준다. 다른 본문은 `409 PUBLICATION_CONFLICT`, 형식 오류(`kind`와 후보 수·링크 불일치, 후보 4곳 이상, 근거 3개 이상, `http(s)` 아닌 링크, 한 메시지에 들어가지 않는 글 포함)는 `400 INVALID_PUBLICATION` |
| `GET /v1/publications/{selectionId}` | `200 {"selectionId", "status", "postedAt", "attempts", "error"}`, 없으면 `404 PUBLICATION_NOT_FOUND`. 관리자 재게시가 있으면 `status`·`postedAt`·`error`는 마지막 재게시 기준이고 `resends`(횟수)가 붙는다 |
| `POST /admin/publications/{selectionId}/resend` | 관리자 재게시(backend #50). 본문 `{"confirmedNotPosted": true}`는 `UNKNOWN`일 때만 필요하다. 텔레그램을 한 번 부르고(자동 재시도 없음) `200 {"selectionId", "resend", "status", "errorCode"}`. 원래 기록은 그대로 두고 `publication_resend`(V2)에 새 행을 남긴다. 거절: `404 PUBLICATION_NOT_FOUND`, `409 ALREADY_POSTED`, `409 CONFIRMATION_REQUIRED`, `409 PUBLICATION_IN_PROGRESS`(아직 게시 중), `503 TELEGRAM_NOT_CONFIGURED`, `400 INVALID_REQUEST` |
| `POST /v1/admin-alerts` | `202`(본문 없음). 평가 서비스가 보내는 `PUBLICATION_HELD`·`PUBLISHED_PARTIAL`·`DELIVERY_FAILED`만 받는다. 형식 오류는 `400 INVALID_ALERT` |

오류 본문은 `{"error": 코드}`다. 상태는 `ACCEPTED`·`POSTED`·`FAILED`(`TELEGRAM_REJECTED` 거절, `TELEGRAM_UNAVAILABLE` 재시도 소진)·`UNKNOWN`(`TELEGRAM_RESPONSE_LOST`)이다. 두 `FAILED` 코드 모두 채널에 올라가지 않은 경우다. `INVALID_ALERT`와 `TELEGRAM_UNAVAILABLE`은 2026-12-13 팀원 B가 정했고 결정 기록 30절(PR #26)에 더한다.

## 게시

- **메시지**: 평문 한 건, 서식 모드 없음, 링크 미리보기 끔(`link_preview_options.is_disabled`). 후보마다 이름·한 줄 요약·핵심 근거(`· 발췌 (기간·단위)`), 그다음 리포트 링크, 맨 끝에 고정 고지 전문. 정상 0개는 "이번 주 신규 관찰 후보 없음 (날짜 기준)"과 고지만. 날짜는 `asOf`의 KST 날짜다. 4096자를 넘으면 근거 발췌 끝을 `…`로 줄인다. 요청과 메시지는 접수할 때 고정 저장한다.
- **발송**: 2초마다 접수된 게시를 하나씩 꺼낸다. 꺼낼 때 발송 시작을 기록하고(같은 SQL 문) 텔레그램을 부른다. 봇 토큰(`TELEGRAM_BOT_TOKEN`)이나 채널(`TELEGRAM_CHANNEL_ID`)이 비어 있으면 꺼내지 않는다(`ACCEPTED`로 남는다).
- **결과 판정**:

| 텔레그램 응답 | 상태 |
| --- | --- |
| `200 ok:true` | `POSTED`(`message_id`·시각 저장) |
| `400`·`401`·`403`(그 밖 `4xx` 포함) | `FAILED`(`TELEGRAM_REJECTED`), 재시도 없음 |
| `429`(`retry_after` 준수), 요청 전 연결 실패 | 첫 시도부터 5분 안에 최대 3회 재시도(연결 실패는 30·60·120초 간격). 그래도 안 되면 `FAILED`(`TELEGRAM_UNAVAILABLE`). 재시도를 기다리는 동안은 발송 시작 기록을 지운다 |
| `5xx`, 읽을 수 없는 응답, 보낸 뒤 타임아웃·끊김 | `UNKNOWN`, 재시도 없음 |
| 발송 시작 기록이 남은 채 재시작 | 재시작 후 첫 발송 회차가 아무것도 꺼내기 전에 `UNKNOWN`으로 바꾼다. 재시도 없음 |

- `FAILED`·`UNKNOWN`은 같은 요청이 다시 와도 게시하지 않는다. 재게시 경로는 B07에서 정한다.
- **기록(V1 `publication`)**: `selection_id` 기본키. 요청·메시지·접수 시각은 다시 쓸 수 없고, `POSTED`·`FAILED`·`UNKNOWN`이 된 행은 바뀌지 않는다. 삭제·`TRUNCATE` 불가.

## 관리자 알림

별도 관리자 채팅(`TELEGRAM_ADMIN_CHAT_ID`, 같은 봇)으로 보낸다. 평가 서비스가 요청한 `PUBLICATION_HELD`·`PUBLISHED_PARTIAL`(일부 기업의 평가가 빠진 채 게시, 평가한 기업 수 포함)·`DELIVERY_FAILED`와 이 서비스가 직접 올리는 `TELEGRAM_FAILED`·`TELEGRAM_UNKNOWN`이다. 배치·선정 ID·사유·설명·시각(KST)과 고지 전문만 담고 리포트 링크는 넣지 않는다. 한 번 보내고 결과는 로그에만 남긴다(봇 토큰은 로그에 남기지 않는다). 관리자 채팅이 비어 있으면 보내지 않고 경고 로그만 남긴다.

## 검증 진입점

Backend 루트에서 `.\gradlew.bat :notification-service:test :notification-service:bootJar`를 사용한다. 텔레그램은 테스트 대역(루프백 HTTP 서버, Mockito)이며 실제 채널로 보내지 않는다. DB 테스트(`PublicationServicePostgresTest`)는 평가 서비스와 같은 격리 DB `buffett_b02_test`와 `B02_TEST_JDBC_*`를 쓴다(준비 방법은 `evaluation-service/README.md`의 "PostgreSQL 이력 테스트 준비"). 환경 변수가 없으면 건너뛴다. `build/test-results/test/TEST-com.buffetttest.notification.PublicationServicePostgresTest.xml`의 `tests="17" skipped="0" failures="0"`로 실행 여부를 확인한다.

### 검증 (2026-12-13, 기준 ed5f78d + 작업 트리)

- `PublicationMessageTest` 9건: FULL 예시가 architecture 예시 글과 같음, 정상 0개는 링크 없이 고지만, KST 날짜, 4096자 초과 시 발췌 줄임(링크·고지 유지), 줄여도 넘으면 `400`, `400` 사례 11종, 예시 유효, 관리자 알림 형식(링크 없음·고지), 평가 서비스가 보낼 수 없는 알림 종류·사유 거부.
- `TelegramClientTest` 8건(루프백 대역): 평문·미리보기 끔·`message_id`, `400`·`401`·`403`·`404` 거절, `429`의 `retry_after`, `5xx`·읽을 수 없는 `200`은 불명, 보낸 뒤 타임아웃은 불명, 연결 거부는 재시도, 토큰 없음, 결과 문자열에 토큰 없음.
- `PublicationControllerTest` 5건: `202`·`404`·`409`·`400` 본문과 예시 일치, 읽을 수 없는 본문의 `400`, 관리자 알림 `202`·`400`.
- `PublicationServicePostgresTest` 17건: 같은 본문 반복(키 순서 무관)은 기존 상태·다른 본문은 `409`, 동시 접수 2건이 한 행, 없는 ID, 게시 한 번과 반복 요청 시 재게시 없음(상태가 `notification-publish-status.json`과 같음), 정상 0개의 링크 없는 글, 응답 유실의 `UNKNOWN`(`notification-publish-unknown.json`과 같음)·관리자 알림·재게시 없음, 거절의 `FAILED`(`notification-publish-failed.json`과 같음)·관리자 알림, `429` 최대 3회 재시도 후 `FAILED`(`TELEGRAM_UNAVAILABLE`, 관리자 알림에 원인 표시), 5분 넘는 대기의 `FAILED`(`TELEGRAM_UNAVAILABLE`), 연결 실패 재시도 후 게시, 발송 중 재시작의 `UNKNOWN`과 미발송 건 게시, 재시작 뒤 이 프로세스가 시작한 발송은 복구가 늦게 끼어들어도 `UNKNOWN`이 되지 않음, 토큰·채널 없음, 기록 수정·삭제 거부, 관리자 알림 1회.
- 실행: 일회용 PostgreSQL 19(127.0.0.1:55432)로 `:notification-service:test :notification-service:bootJar --rerun-tasks` 종료 코드 0, 39건 통과, 실패 0, 스킵 0. 같은 DB에 두 서비스 jar를 띄워 마이그레이션과 `202`·`200`·`404`·`409`·`400` 응답을 확인했다(토큰 없음, 발송 없음).

### 남은 점

- 실제 채널·관리자 채팅으로의 게시는 M1에서 승인된 테스트 채널로 확인한다.
- `INVALID_ALERT`·`TELEGRAM_UNAVAILABLE`을 architecture 결정 기록 30절과 examples README에 반영해야 한다(PR #26).
