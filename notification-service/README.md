# 알림 서비스

대상은 개발 일정 체크리스트의 B04다. 기준은 architecture 결정 기록 30절(PR #26, 2026-12-11 팀원 B 확정)과 examples §3이다. 평가 서비스가 넘긴 게시 요청을 텔레그램 채널에 한 번 게시하고, 그 결과와 관리자 알림을 맡는다.

## API (내부망 전용)

Gateway는 이 경로를 라우팅하지 않는다. 홈 서버에서 8083을 밖에 열지 않는다. 별도 인증은 없다.

| 요청 | 응답 |
| --- | --- |
| `POST /v1/publications` | `202 {"selectionId", "status"}`. 같은 `selectionId`에 같은 본문(JSON 값 비교)이면 새로 게시하지 않고 기존 상태를 돌려준다. 다른 본문은 `409 PUBLICATION_CONFLICT`, 형식 오류(`kind`와 후보 수·링크 불일치, 후보 4곳 이상, 근거 3개 이상, `http(s)` 아닌 링크, 한 메시지에 들어가지 않는 글 포함)는 `400 INVALID_PUBLICATION` |
| `GET /v1/publications/{selectionId}` | `200 {"selectionId", "status", "postedAt", "attempts", "error"}`, 없으면 `404 PUBLICATION_NOT_FOUND`. 관리자 재게시가 있으면 `status`·`postedAt`·`error`는 마지막 재게시 기준이고 `resends`(횟수)가 붙는다 |
| `POST /admin/publications/{selectionId}/resend` | 관리자 재게시(backend #50). 본문 `{"confirmedNotPosted": true}`는 `UNKNOWN`일 때만 필요하다. 텔레그램을 한 번 부르고(자동 재시도 없음) `200 {"selectionId", "resend", "status", "errorCode"}`. 원래 기록은 그대로 두고 `publication_resend`(V2)에 새 행을 남긴다. 거절: `404 PUBLICATION_NOT_FOUND`, `409 ALREADY_POSTED`, `409 CONFIRMATION_REQUIRED`, `409 PUBLICATION_IN_PROGRESS`(아직 게시 중), `503 TELEGRAM_NOT_CONFIGURED`, `400 INVALID_REQUEST` |
| `POST /v1/admin-alerts` | `202`(본문 없음). 평가 서비스가 보내는 `PUBLICATION_HELD`·`PUBLISHED_PARTIAL`·`DELIVERY_FAILED`·`EVALUATION_FAILED`·`EVALUATION_FINISHED`·`RECOVERY_FINISHED`만 받는다. 형식 오류는 `400 INVALID_ALERT` |

오류 본문은 `{"error": 코드}`다. 상태는 `ACCEPTED`·`POSTED`·`FAILED`(`TELEGRAM_REJECTED` 거절, `TELEGRAM_UNAVAILABLE` 재시도 소진)·`UNKNOWN`(`TELEGRAM_RESPONSE_LOST`)이다. 두 `FAILED` 코드 모두 채널에 올라가지 않은 경우다. `INVALID_ALERT`와 `TELEGRAM_UNAVAILABLE`은 2026-12-13 팀원 B가 정했고 결정 기록 30절(PR #26)에 더한다.

## 게시

- **메시지**: 평문 한 건, 서식 모드 없음, 링크 미리보기 끔(`link_preview_options.is_disabled`). 후보마다 이름·한 줄 요약, 그다음 리포트 링크, 맨 끝에 고정 고지 전문. 근거는 리포트에만 있다(요청의 `keyEvidence`는 받아서 검사·저장하지만 글에 넣지 않는다). 정상 0개는 "이번 주 신규 관찰 후보 없음 (날짜 기준)"과 고지만. 날짜는 `asOf`의 KST 날짜다. 4096자를 넘으면 `400`. 요청과 메시지는 접수할 때 고정 저장한다.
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

## 오늘의 명언

평일 08:55(KST)에 채널로 명언을 하나 보낸다(결정 기록 57절). 알림음과 고정 고지 문구가 없고, 게시 기록(`publication`)에 남기지 않는다.

- **목록(V5 `daily_quote`)**: 유명한 명언 100개의 인물·출처·위치·링크와, 뜻을 풀어 쓴 문장(`gist`)이다. 출처를 확인한 행(`source_checked`, 지금 90개)만 보낸다.
- **형식**: 기본은 `gist`를 따옴표 없이 "풀어 씀"이라고 밝히고 원문 링크와 함께 보낸다. `text`(원문을 번역한 문장)를 채운 행은 "오늘의 명언"으로 따옴표를 붙여 보낸다. 풀어 쓴 문장을 `text`에 넣지 않는다.
- **인용으로 바꾸기**: `url`에서 `search_phrase`를 찾아 원문을 확인하고 `UPDATE notification.daily_quote SET text = '번역문' WHERE id = 1;`처럼 넣는다. 재배포는 필요 없다. 특정 종목을 언급하거나 매수·매도를 부추기는 문장은 넣지 않는다.
- **순서**: 평일 수로 계산해 한 바퀴에 모두 한 번씩 나온다. 바퀴마다 순서를 다시 섞되, 같은 명언은 목록 절반만큼의 평일이 지나야 다시 나온다. 목록을 고치면 순서도 바뀐다.
- **실패**: 다시 보내지 않고 로그만 남긴다. 08:55에 서비스가 꺼져 있던 날도 건너뛴다. 봇 토큰이나 채널이 비어 있으면 보내지 않는다.

## 관리자 알림

별도 관리자 채팅(`TELEGRAM_ADMIN_CHAT_ID`, 같은 봇)으로 보낸다. 평가 서비스가 요청한 `PUBLICATION_HELD`·`PUBLISHED_PARTIAL`(일부 기업의 평가가 빠진 채 게시, 평가한 기업 수 포함)·`DELIVERY_FAILED`·`EVALUATION_FAILED`·`EVALUATION_FINISHED`·`RECOVERY_FINISHED`와 이 서비스가 직접 올리는 `PUBLISHED`·`TELEGRAM_FAILED`·`TELEGRAM_UNKNOWN`이다. 배치·선정 ID·사유·설명·시각(KST)과 고지 전문만 담고 리포트 링크는 넣지 않는다. 관리자가 할 일이 있으면 끝에 `안내` 줄로 명령을 붙인다. 한 번 보내고 결과는 로그에만 남긴다(봇 토큰은 로그에 남기지 않는다). 관리자 채팅이 비어 있으면 보내지 않고 경고 로그만 남긴다.

| 종류 | 보내는 곳·때 | 내용 |
| --- | --- | --- |
| `PUBLISHED` | 이 서비스. 첫 게시든 관리자 재게시든 채널 게시가 `POSTED`로 확정될 때 | 후보 수(또는 후보 없음 공지)와 기준일, 재게시면 회차. 선정당 `POSTED`는 한 번뿐이라 최대 1회. 일부 기업이 빠진 게시인지는 평가 서비스의 `PUBLISHED_PARTIAL`이 알린다 |
| `TELEGRAM_FAILED`·`TELEGRAM_UNKNOWN` | 이 서비스. 게시·재게시가 실패하거나 결과를 모를 때 | 안내: `/resend <선정 ID>`. `UNKNOWN`은 채널에 글이 없음을 확인한 뒤에만 |
| `EVALUATION_FAILED` | 평가 서비스의 주간 평가. 사유 `SMALL`(재시도 뒤 남은 실패·미평가, 평가를 마친 기업 없음, 스냅샷 없음)·`LARGE`(재선정 뒤에도 실패, 기록 기한 안에 결과 없음), 중간에 멈추면 그 단계 | 본문에 `sunday`·`decisionAt`(게시 결정 시각)이 필수다. 안내: 결정 전이면 `/recover <일요일>`, 지났으면 `/status`로 확인 |
| `RECOVERY_FINISHED` | 평가 서비스의 관리자 재평가(#50)가 끝날 때 | `occurredAt` 없이 와도 받고(도착 시각을 쓴다), `selectionStatus`·`evaluated`·`total`·`publishable`로 설명을 만든다. 사유는 없거나 `ALREADY_DECIDED` |
| `EVALUATION_FINISHED` | 평가 서비스의 주간 평가가 마지막 선정을 마감까지 `COMPLETED`로 기록할 때(#57) | "평가를 마쳤습니다: 30곳 중 30곳, 선정 SELECTED, 게시 가능". 안내: 수동 실행이면 `/publish <일요일>`, 정기 실행이면 결정 시각에 자동 게시. 게시할 수 없으면 보류(HELD)로 확정된다는 것과 `/recover <일요일>`. `occurredAt`은 없어도 받는다 |

알림 전송이 실패하거나 늦어도 게시 상태·평가 기록은 바뀌지 않는다.

## 관리자 채팅 명령 (B08-01·B08-02)

관리자 채팅의 명령을 텔레그램 `getUpdates` 롱 폴링으로 받아, 관리자 API(backend #50)를 HTTP로 부르고 결과를 같은 채팅에 회신한다. 웹훅이 아니라 밖에 포트를 열지 않는다.

| 명령 | 하는 일 |
| --- | --- |
| `/status [일요일]` | 평가 서비스 `GET /admin/weekly/status`. 배치·기준 시점·마감, Small 집계와 완료되지 않은 기업, 선정 시도, 게시 결정, 채널 게시 상태, 리포트 ID를 한 메시지로 보낸다. 날짜를 빼면 가장 최근 주다. KST 오늘 또는 그 이전의 가장 가까운 일요일을 보고, 그 주 배치가 아직 없으면(일요일 09:00 전) 한 주 전을 본다 |
| `/evaluate [일요일]` | 아직 돌지 않은 주를 지금 선별·평가한다(#57). 날짜를 빼면 이번 주 일요일. 상태를 읽어 이미 실행한 주면 코드를 주지 않고, 아니면 실제 모델 비용이 든다는 요약과 확인 코드를 준다. 확인하면 `POST /admin/weekly/evaluate`, `202`면 "시작함, 끝나면 `EVALUATION_FINISHED`로 알림" |
| `/recover [일요일]` | 상태를 읽어 다시 평가할 기업 수를 보여 주고 확인 코드를 준다. 게시가 결정된 주는 코드를 주지 않는다. 확인하면 `POST /admin/weekly/recover` |
| `/publish [일요일]` | 선정이 끝난 주의 게시를 지금 결정한다(#57). 날짜를 빼면 이번 주 일요일. 상태를 읽어 현재 선정이 없거나 `COMPLETED`가 아니거나 평가가 도는 중(`running`)이거나 이미 결정된 주면 코드를 주지 않는다. 요약에 현재 선정 상태·`publishable`을 넣고, 게시할 수 없으면 보류(HELD)로 확정된다고 적는다. 확인하면 `POST /admin/weekly/publish` |
| `/resend <선정 ID>` | 게시 상태를 읽는다. `FAILED`면 확인 코드를, `UNKNOWN`이면 채널에 글이 없는지 먼저 확인하라는 경고와 함께 확인 코드를 준다. `POSTED`·게시 중이면 코드를 주지 않는다. 확인하면 이 서비스의 `POST /admin/publications/{selectionId}/resend`를 HTTP로 부른다(`UNKNOWN`이었으면 `confirmedNotPosted: true`) |
| `/revoke <리포트 ID> <사유>` | 사유와 함께 확인 코드를 준다. 확인하면 평가 서비스 `POST /admin/reports/{reportId}/revoke` |
| `/quote` | "오늘의 명언" 목록에서 하나를 랜덤으로 골라 채널에 올라갈 글과 확인 코드를 보여 준다. 확인하면 미리 본 그 글을 한 번 올린다. 평일 08:55 발송은 그대로 나간다 |
| `/confirm <코드>` | 위 여섯 명령 중 하나를 실행한다 |
| `/help` | 명령 안내 |

- **2단계 확인(V3 `admin_confirmation`, V4에서 `EVALUATE`·`PUBLISH`, V6에서 `QUOTE` 추가)**: 되돌릴 수 없는 여섯 명령은 실행할 내용과 6자리 코드만 보여 준다. 코드는 요청한 관리자만, 5분 안에, 한 번 쓸 수 있다. 쓰는 순간을 SQL 한 문으로 기록하므로 같은 코드를 두 번 보내도 한 번만 실행된다. 다른 관리자의 코드, 만료된 코드, 쓴 코드, 없는 코드는 이유를 회신하고 실행하지 않는다. 코드 행은 쓴 시각 말고는 바뀌지 않고 지울 수 없다.
- **관리자 API 호출**: 각 API를 한 번만 부르고 다시 부르지 않는다. 연결하지 못했으면 "실행되지 않았다"고, 보낸 뒤 응답을 받지 못했으면(재게시는 채널 게시와 관리자 알림을 기다리므로 60초) "결과를 알 수 없으니 `/status`로 확인하기 전에는 다시 요청하지 말라"고 회신한다. 오류 코드(`ALREADY_DECIDED`·`RECOVERY_RUNNING`·`ALREADY_CLAIMED`·`NO_TARGETS`·`ALREADY_POSTED`·`CONFIRMATION_REQUIRED` 등)는 한국어 설명으로 바꿔 회신한다.
- **회신**: 평문 한 건, 4096자 이내(넘으면 줄 끝에서 자르고 "… (길어서 생략)"). 선정 ID·리포트 ID는 넣지만 리포트 링크와 토큰은 넣지 않는다. 명령이 아닌 글에는 회신하지 않는다.

| 설정 | 환경 변수 | 기본값 |
| --- | --- | --- |
| `telegram.admin-bot.polling-enabled` | `TELEGRAM_ADMIN_POLLING` | `false`. 한 봇은 한 프로세스만 폴링할 수 있어 홈 서버에서만 켠다 |
| `telegram.admin-chat-id` | `TELEGRAM_ADMIN_CHAT_ID` | 관리자 알림과 같은 채팅 |
| `evaluation.url` | `EVALUATION_URL` | `http://localhost:8082`(Compose는 `http://evaluation-service:8082`) |
| `telegram.admin-bot.notification-url` | `ADMIN_NOTIFICATION_URL` | `http://localhost:8083`(이 서비스) |
| `telegram.admin-bot.confirm-ttl` | | `PT5M`(확인 코드 유효 시간) |
| `telegram.admin-bot.wait` | | `PT50S`(롱 폴링 대기) |
| `telegram.admin-bot.stale-after` | | `PT5M`. 이보다 오래된 명령은 실행하지 않는다 |

- **전용 스레드** `admin-bot-poller`에서 돈다. 폴링을 켰는데 봇 토큰·관리자 채팅·사용자 ID 중 하나가 비었거나 숫자가 아니면 시작하지 않는다.
- **권한**: 관리자 채팅(비공개, 관리자만 참여)에서 보낸 글만 처리한다. 방이 비공개이고 관리자만 들어와 있으므로 그 방의 멤버 누구나 명령할 수 있다(별도 사용자 목록 없음). 다른 채팅(봇과의 개인 채팅 포함), 봇, 글이 아닌 메시지는 응답 없이 무시한다. 확인 코드는 방 안에서도 요청한 사람만 쓸 수 있다. 그룹에서 봇이 모든 명령을 받도록 봇을 그 방의 관리자로 두거나 BotFather `/setprivacy`로 프라이버시 모드를 끈다.
- **최대 한 번 실행**: 받은 업데이트마다 `admin_update`(V3)에 `update_id`를 먼저 기록하고 그다음 처리한다. 이미 기록된 업데이트는 건너뛴다. 그래서 텔레그램이 같은 업데이트를 다시 보내거나, 기록과 실행 사이에 재시작해도 같은 명령이 다시 실행되지 않는다. 이렇게 사라진 명령은 관리자가 `/status`로 확인하고 다시 보낸다. 다음 폴링은 기록된 가장 큰 `update_id` 다음부터 받는다. 기록하지 못한 업데이트는 실행하지 않고 다음 폴링에서 다시 받는다.
- **기록(V3 `admin_update`)**: `update_id`·받은 시각·결과(`ACCEPTED` 처리, `IGNORED` 무시, `STALE` 오래됨)만 남기고, 글 내용과 보낸 사람은 남기지 않는다. 수정·삭제·`TRUNCATE` 불가.
- **텔레그램 오류**: `409`(다른 폴러나 웹훅이 있음)는 30초, 그 밖의 `4xx`(토큰 오류 등)는 5분, `429`·`5xx`·타임아웃은 5초 또는 `retry_after`만큼 기다린 뒤 다시 폴링한다. 봇 토큰은 로그에 남기지 않는다.

## 패키지

| 패키지 | 하는 일 |
|---|---|
| `notification` | 앱, 공용 오류(`RequestRejected`·`ApiErrors`), 고지 문구(`Notice`) |
| `notification.publication` | 채널 게시·재게시 API와 기록 |
| `notification.alert` | 관리자 알림 API(`/v1/admin-alerts`)와 발송 |
| `notification.adminbot` | 관리자 채팅 명령(`AdminBot` 명령 해석·확인 절차, `AdminReplies` 답장 문구) |
| `notification.quote` | 오늘의 명언 발송과 후보 목록 |
| `notification.telegram` | 텔레그램 Bot API |

의존은 `publication → alert → telegram`, `adminbot → quote, telegram`, `quote → telegram`, 모두 → `notification` 한 방향이다.

## 검증 진입점

Backend 루트에서 `.\gradlew.bat :notification-service:test :notification-service:bootJar`를 사용한다. 텔레그램은 테스트 대역(루프백 HTTP 서버, Mockito)이며 실제 채널로 보내지 않는다. DB 테스트(`*PostgresTest`)는 평가 서비스와 같은 격리 DB `buffett_b02_test`와 `B02_TEST_JDBC_*`를 쓴다(준비 방법은 `evaluation-service/README.md`의 "PostgreSQL 이력 테스트 준비"). 환경 변수가 없으면 건너뛴다. `build/test-results/test/TEST-com.buffetttest.notification.publication.PublicationServicePostgresTest.xml`의 `tests="17" skipped="0" failures="0"`로 실행 여부를 확인한다.

### 검증 (2026-12-13, 기준 ed5f78d + 작업 트리)

- `PublicationMessageTest` 9건: FULL 예시가 architecture 예시 글과 같음, 정상 0개는 링크 없이 고지만, KST 날짜, 근거는 글에 넣지 않음, 4096자를 넘으면 `400`, `400` 사례 11종, 예시 유효, 관리자 알림 형식(링크 없음·고지), 평가 서비스가 보낼 수 없는 알림 종류·사유 거부.
- `TelegramClientTest` 8건(루프백 대역): 평문·미리보기 끔·`message_id`, `400`·`401`·`403`·`404` 거절, `429`의 `retry_after`, `5xx`·읽을 수 없는 `200`은 불명, 보낸 뒤 타임아웃은 불명, 연결 거부는 재시도, 토큰 없음, 결과 문자열에 토큰 없음.
- `PublicationControllerTest` 5건: `202`·`404`·`409`·`400` 본문과 예시 일치, 읽을 수 없는 본문의 `400`, 관리자 알림 `202`·`400`.
- `PublicationServicePostgresTest` 17건: 같은 본문 반복(키 순서 무관)은 기존 상태·다른 본문은 `409`, 동시 접수 2건이 한 행, 없는 ID, 게시 한 번과 반복 요청 시 재게시 없음(상태가 `notification-publish-status.json`과 같음), 정상 0개의 링크 없는 글, 응답 유실의 `UNKNOWN`(`notification-publish-unknown.json`과 같음)·관리자 알림·재게시 없음, 거절의 `FAILED`(`notification-publish-failed.json`과 같음)·관리자 알림, `429` 최대 3회 재시도 후 `FAILED`(`TELEGRAM_UNAVAILABLE`, 관리자 알림에 원인 표시), 5분 넘는 대기의 `FAILED`(`TELEGRAM_UNAVAILABLE`), 연결 실패 재시도 후 게시, 발송 중 재시작의 `UNKNOWN`과 미발송 건 게시, 재시작 뒤 이 프로세스가 시작한 발송은 복구가 늦게 끼어들어도 `UNKNOWN`이 되지 않음, 토큰·채널 없음, 기록 수정·삭제 거부, 관리자 알림 1회.
- 실행: 일회용 PostgreSQL 19(127.0.0.1:55432)로 `:notification-service:test :notification-service:bootJar --rerun-tasks` 종료 코드 0, 39건 통과, 실패 0, 스킵 0. 같은 DB에 두 서비스 jar를 띄워 마이그레이션과 `202`·`200`·`404`·`409`·`400` 응답을 확인했다(토큰 없음, 발송 없음).

### 검증: 관리자 채팅 명령 B08-01·B08-02 (2026-12-21, 기준 8f79b3a + 작업 트리)

- `TelegramClientTest` 4건 추가(총 12건, 루프백 대역): `getUpdates`의 경로·`offset`·`timeout`·`allowed_updates`, 첫 폴링의 `offset` 없음, `409`는 충돌·`401`은 거절, `429`(`retry_after`)·`5xx`·읽을 수 없는 `200`·타임아웃은 재시도, 결과 문자열에 토큰 없음.
- `AdminBotPollerTest` 11건(텔레그램 Mockito, 기록은 메모리 대역): 관리자 채팅방 멤버 누구나의 글이 처리기로 넘어감(봇·개인 채팅·다른 방 제외), 다른 채팅·개인 채팅·봇·글 아닌 메시지·수정된 메시지는 무시하고 응답 없음, 5분 넘은 명령은 실행 안 함, 같은 업데이트 반복 전달 시 한 번만 실행하고 `offset` 전진, 재시작 뒤 기록된 업데이트 다음부터 받고 다시 온 업데이트는 실행 안 함, 기록 실패한 업데이트는 실행하지 않고 다시 받음, 처리기 실패는 다시 실행하지 않고 다음 명령은 실행, 텔레그램 오류별 대기, 기본 꺼짐·설정 누락·숫자 아닌 방 ID·처리기 없음이면 시작 안 함, 전용 스레드의 시작·정지.
- `AdminApiTest` 3건(루프백 대역): 명령마다 경로·쿼리·본문(`reason`, `confirmedNotPosted`)으로 한 번씩 호출, 오류 본문의 코드 보존, 연결 거부는 미발송·응답 없음은 결과 불명이고 다시 부르지 않음.
- `AdminBotTest` 12건(관리자 API·텔레그램 Mockito, 확인 코드는 메모리 대역): 도움말·알 수 없는 명령·사용법, 명령 아닌 글은 회신 없음, 날짜 없는 `/status`는 가장 최근 일요일이고 배치가 없으면 한 주 전을 한 번만 조회, 일요일 아닌 날짜 거부, #50 계약 예시의 상태 응답을 ID는 있고 링크 없이 한 메시지로, 400개 기업도 4096자 이내, `/recover`·`/resend`·`/revoke`는 코드만 주고 API 호출 0회, `/confirm` 한 번에 호출 1회·같은 코드 재사용 거부, 다른 관리자·만료·없는 코드 거부, 게시 결정된 주·`POSTED`·게시 중·없는 선정은 코드 없음, `UNKNOWN` 재게시만 `confirmedNotPosted`, 응답 없음·`409`·미발송 회신과 재호출 없음, 재게시가 다시 불명이면 다시 보내지 말라는 회신, 폐기 사유 전달.
- `AdminBotPostgresTest` 8건: V1→V2→V3 순서 적용, 업데이트당 한 행과 마지막 `update_id`, 같은 업데이트 동시 기록 8건 중 1건만 성공, 기록 수정·삭제·`TRUNCATE`·잘못된 결과 값 거부, 재시작해도 같은 명령 1회만 실행, 확인 코드는 요청한 관리자만·한 번만·만료 전에만 쓰임, 같은 코드 동시 확인 8건 중 1건만 실행, 코드의 재사용·대상·만료 변경·삭제·잘못된 행 거부.
- 실행: 일회용 PostgreSQL 19(127.0.0.1:55432)로 `:notification-service:test :notification-service:bootJar :evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0. 알림 서비스 87건 통과(실패 0, 스킵 0), 평가 서비스 206건 통과(실패 0, 스킵 5: 외부 서비스가 필요한 `*LiveTest`). 빈 테이블에서 마지막 `update_id`를 읽지 못해 폴링이 시작되지 않던 오류를 DB 테스트에서 찾아 고쳤다.
- 로컬 왕복(일회용 DB, 텔레그램은 루프백 대역, 실제 텔레그램 연결 없음): 두 서비스 jar를 띄우고 폴링을 켰다. 채널 첫 게시를 대역이 `500`으로 받아 `UNKNOWN`이 된 게시에 `/resend` → 채널 확인 경고와 코드 → `/confirm` → 실제 재게시 API(`confirmedNotPosted: true`)로 채널 두 번째 게시, 상태 `POSTED`·`resends: 1`. 같은 코드 재전송은 거부했다. `/status`·`/recover`는 실제 평가 서비스의 `BATCH_NOT_FOUND`를, `/revoke` 확인은 `REPORT_NOT_FOUND`를 회신했다. 허용되지 않은 사용자 2건과 다른 채팅 1건은 회신 없이 `IGNORED`로만 남았다(`ACCEPTED` 9, `IGNORED` 3). 이 왕복은 사용자 허용 목록이 있던 때의 것이고, 이후 방 멤버 누구나로 바꿨다. 로그에 봇 토큰 없음.

### 검증: 관리자 알림 추가 B08-03 (2026-12-21, 기준 90151c0 + 작업 트리)

- `PublicationMessageTest` 2건 추가·1건 보강(총 11건): `EVALUATION_FAILED`의 형식과 `/recover` 안내(결정 전·후), 잘못된 단계·`sunday` 없음 거부, 재평가가 보내는 그대로의 `RECOVERY_FINISHED`(`occurredAt` 없음·`ALREADY_DECIDED`·`NOT_RECORDED`) 수용과 설명, 다른 사유·상태 없음 거부, `occurredAt`은 `RECOVERY_FINISHED`만 생략 가능, `PUBLISHED`는 외부에서 받지 않음, 사유 없는 `PUBLICATION_HELD`는 `500`이 아니라 `400`.
- `PublicationControllerTest` 1건 추가(총 6건): 재평가 본문 그대로의 `RECOVERY_FINISHED`가 `202`.
- `PublicationServicePostgresTest` 2건 추가·3건 보강(총 19건): 첫 게시 뒤 `PUBLISHED` 1회(링크 없음, 반복 요청에도 1회), 정상 0개의 `PUBLISHED`, 실패 알림의 `/resend` 안내, 재게시 성공의 `PUBLISHED`(회차 표시)와 다시 거절된 재게시 뒤에도 1회, 관리자 채팅이 실패해도 게시는 `POSTED` 그대로.
- 실행: 일회용 PostgreSQL 19로 두 모듈 `test`·`bootJar --rerun-tasks` 종료 코드 0. 알림 서비스 92건 통과(실패 0, 스킵 0), 평가 서비스 216건 통과(실패 0, 스킵 5: `*LiveTest`).

### 검증: 수동 실행 명령과 평가 완료 알림 (backend #57, 2026-12-21, 기준 ccec2a4 + 작업 트리)

- `AdminBotTest` 5건 추가(총 17건): `/evaluate`는 날짜를 빼면 이번 주 일요일, 코드만 주고 확인 뒤 API 1회와 시작 회신, 이미 실행한 주·일요일 아닌 날짜는 코드 없음, 확인 사이에 점유되면 `ALREADY_CLAIMED` 설명. `/publish`는 현재 선정 상태·`publishable` 요약과 확인 뒤 API 1회, 게시할 수 없으면 보류 확정 경고와 `/recover` 안내, 이미 결정·평가 중·선정 없음·미완료·배치 없음은 코드 없고 API 0회.
- `PublicationMessageTest` 2건 추가(총 13건): `EVALUATION_FINISHED` 문구와 안내(수동·정기, 게시 가능·불가), 필수 필드 없음·사유 있음은 `400`.
- `AdminBotPostgresTest` 1건 추가·1건 보강: V1–V4 순서 적용, `EVALUATE`·`PUBLISH` 코드의 1회 사용, 그 밖의 명령은 제약 위반.
- 실행: 일회용 PostgreSQL 19로 두 모듈 `test`·`bootJar --rerun-tasks` 종료 코드 0. 알림 서비스 101건 통과(실패 0, 스킵 0), 평가 서비스 221건 통과(실패 0, 스킵 5: `*LiveTest`). 실제 텔레그램·실 모델은 부르지 않았다.

### 검증: 패키지 분리 (2026-12-22, 기준 bd83e23 + 작업 트리)

- 한 패키지에 있던 17개 클래스를 위 표대로 나눴다. 동작 변경은 없다. 다만 읽을 수 없는 관리자 알림 본문의 오류 코드가 `INVALID_PUBLICATION`에서 `INVALID_ALERT`로 바뀌었다(관리자 알림 API가 게시 컨트롤러에서 떨어져 나오면서).
- `PublicationRejected` → `RequestRejected`(관리자 알림 오류도 같이 쓴다), 오류 응답은 `ApiErrors` 하나에서 만든다. 관리자 알림 테스트는 `PublicationMessageTest`·`PublicationControllerTest`에서 `AdminAlertsTest`·`AdminAlertControllerTest`로 옮겼다.
- 실행: 일회용 PostgreSQL 19로 `:notification-service:test` 105건 통과(실패 0, 스킵 0). 1건은 읽을 수 없는 관리자 알림 본문의 `400 INVALID_ALERT`.

### 남은 점

- 홈 서버 관리자 채팅 왕복과 알림 수신(B08-04)은 아직이다.
- 실제 채널·관리자 채팅으로의 게시는 M1에서 승인된 테스트 채널로 확인한다.
- `INVALID_ALERT`·`TELEGRAM_UNAVAILABLE`을 architecture 결정 기록 30절과 examples README에 반영해야 한다(PR #26).
