# 평가 서비스 B02 작업 기록

대상은 개발 일정 체크리스트의 B02-01~B02-04다. B01 워커 완료를 선행으로 사용한다. B02-01의 게시 확정은 B03 검증과 B04 발신 경계까지 연결한 뒤 판정한다. 실제 Processor 연결·복구와 공유 환경 검증은 B02·M1에 남긴다.

## 사전 선별 입력

### 기존 확정 계약

결정 기록 §12·15–16의 세 관점(저평가, 수익성·건전성, 실적 개선)과 세 공통 제외 조건(최근 5영업일 연속 거래량 0, 연간 재무 3개년 미만, 자본총계 음수)을 사용한다. 사업 부문 라벨이 준비되기 전에는 DART 중분류를 쓴다. 선별용 지표와 Small의 사업연도 공통표는 정의와 기간을 구분한다. [결정 기록 §12](../../buffett-test-architecture/docs/결정_기록.md#12-사전-선별-규칙-2026-11-27) · [운영 스냅샷 스키마](https://github.com/Buffett-Test/buffett-test-architecture/blob/main/docs/architecture/스냅샷_스키마.md)

`GET /v1/screening-metrics?priceDate&asOf`의 현행 생산 코드는 `priceDate`에 `YYYYMMDD`를 받아 실제 거래일을 ISO 날짜로 돌려준다. 응답은 `priceDate`, `asOf`, `companies`, `failed`를 포함한다. `companies[]`에는 기업 ID, 이름, 시장, 시총, 아래 제외 판정 지표 및 `issues`가 있다. `failed[]`는 수집 전 등으로 기업 자료를 구성하지 못한 사유다. 응답 표본은 아래 팀원 A 인계 확인을 따른다. [배치 조회 코드](../data-service/src/main/java/com/buffetttest/data/valuation/ValuationService.java)

| 기존 필드 | 현재 생산 의미 | 공통 제외 판정 |
| --- | --- | --- |
| `companies[].zeroVolumeDays5` | 기준일까지 최근 5거래일 중 거래량 0인 날의 수. 거래정지일은 거래량 0으로 들어간다. 그 5거래일 구간에 시세를 받지 않은 평일이 있거나 5거래일이 쌓이지 않았으면 `null`이다(결정 기록 §22). 5년 시세 구간의 빈 날과는 무관하다. | 5건이면 제외. `null`은 판정 불가로 제외한다(§21). |
| `screeningMetrics[]`의 `ANNUAL_YEARS` | `value`는 연간 재무가 확보된 사업연도 수이며 최대 5, `periodType=FY`, `unit=COUNT`다. 연간 재무가 없으면 `null`이 아니라 0이다. | 3개년 미만(0 포함)이면 제외. |
| `screeningMetrics[]`의 `TOTAL_EQUITY` | 최신 보고 시점의 기말 자본총계. `periodType=QUARTER`, `unit=KRW`이며 최근 분기 보고서에 값이 없으면 `value=null`과 사유를 제공한다. 공통 제외 판정값 중 실제로 `null`이 되는 것은 이것뿐이다. | 음수면 제외. `null`은 판정 불가로 제외한다(§21). |

[거래량 계산](../data-service/src/main/java/com/buffetttest/data/krx/PriceHistory.java) · [재무 지표 계산](../data-service/src/main/java/com/buffetttest/data/valuation/Metrics.java)

### B02 선별 결정

- 지난주 후보 중 공통 제외에 해당하지 않는 기업을 우선 포함한다. 제외한 기존 후보는 사유를 남긴다.
- 전체 30개를 목표로 남은 자리를 세 관점에 최대한 균등 배분한다. 이미 뽑힌 기업은 건너뛰고 해당 관점의 다음 순위로 채운다.
- 동일 점수는 기업 ID 오름차순으로 정한다. 필수 지표 결측은 해당 관점에서 제외하되 다른 관점의 적격 여부는 별도로 판단한다. 결측을 0으로 채우거나 추정하지 않는다.
- 한 관점의 적격 기업이 부족하면 다른 관점의 적격 기업으로 보충한다. 전체 적격 풀이 30개보다 작으면 실제 수와 부족 사유를 기록한다. M1 단순화는 별도 합의가 있어야 한다.

### 팀원 A 인계 확인 (2026-12-11)

- 생산 코드: Backend `origin/main` 78375eb(PR #9 업종·유형, PR #10 거래량 0일 수)의 `ValuationController.screening`·`Industry`·`PriceHistory.zeroVolumeDays5`. 문서: architecture `main` bd2fe8c(결정 기록 §20–22, examples/README 1-2절). 이 작업 브랜치(기준 96b0d57)에는 아직 병합되지 않았다.
- 기업마다 `industryCode`·`industryDivision`(앞 두 자리)·`companyType`(`GENERAL`·`CYCLICAL`·`BANK_INSURANCE`·`CAPITAL_MARKETS`·`HOLDING`, 결정 기록 §26). 옛 값 `FINANCIAL`은 계약 위반으로 거부한다. 기업개황에 업종코드가 없으면 세 값이 모두 `null`이다. 현재 구성종목 350곳의 업종코드 결측은 0곳이고(A 확인), `null`은 DART 조회 실패 때만 생긴다.
- 지표 항목의 키는 `name`이다. 평가 서비스는 27개를 필수로 받고(순부채/EBITDA는 결정 기록 §27에서 제외, 있어도 읽지 않음), 결측은 `value: null` + `reason`. 기준일 시세가 없는 기업은 `companies`가 아니라 `failed`에 들어간다.
- 요청 전체 실패는 `priceDate` 공개 전 409뿐이고 본문 `message`에 사유가 있다. 금요일(결정 기록 36절, 이전에는 목요일) 휴장이면 응답 `priceDate`가 직전 거래일이다.
- 결측 처리는 결정 기록 §21로 확정했다. 업종·유형 `null`은 저평가·수익성 관점에서만 제외하고, 공통 제외 판정값 `null`은 통과로 보지 않고 제외한다. 350곳의 자본총계 결측 비율은 첫 전체 수집 뒤 A가 알려 준다.
- 표본 세 개(SK하이닉스·KB금융·HLB)를 `src/test/resources/screening/`에 복사해 계약 테스트에 쓴다. 공개 표본은 KRX 값(시총·PER·PBR·PER_NORMALIZED_5Y)이 가려져 있어 저평가 관점의 실제 순위는 확인하지 못했다.

## B02-02 사전 선별과 평가 대상 등록

일요일 09:00 KST 스케줄이 그 주 계획이 없으면 `GET /v1/screening-metrics?priceDate=금요일&asOf=토요일 09:00`을 조회해 선별하고(`WeeklyScreeningPlanner`), 결과를 `stageWeeklyPlan`으로 등록한 뒤 B02-01의 점유·스냅샷·Small 접수로 넘어간다. 이미 등록된 계획은 다시 선별하지 않는다. 조회·계약 위반·적격 0개면 계획 없이 기록만 남기고 외부 호출을 더 하지 않는다. `batchId`는 평가 일요일의 ISO 주(예 `2026-W51`), `priceDate`는 응답의 실제 거래일이다. 배치 승인 조건(`conditions`)은 두지 않고 빈 목록으로 등록한다(2026-12-11 결정). 계약 v2상 필수조건 없음으로 처리되며, 조건을 도입하면 설정 파일에 고정해 다음 주 배치부터 적용한다. 등록한 배치의 조건은 복구·재선정에서도 바꾸지 않는다. 선별 결과(선정·관점별 순위·표시, 공통 제외, 관점 제외 사유, 지난주 후보 제외 사유, 부족 수)와 전체 기업의 입력·점수는 `evaluation_weekly_plan.screening`(V3)에 함께 저장한다([선별 기록](#선별-기록-b09-04)).

| 단계 | 규칙 (`WeeklyScreening`) |
| --- | --- |
| 데이터 실패 | `failed[]` 기업은 선별하지 않고 사유를 기록한다. |
| 공통 제외 | 거래량 0이 5일, 연간 재무 3개년 미만, 자본총계 음수. 판정 값이 `null`이면 통과로 보지 않고 `*_UNKNOWN`으로 제외한다. |
| 저평가 | 일반 PER, 은행·보험·증권·자본시장·지주 PBR, 사이클 5개년 정상화 PER + PBR. 업종 내 백분위와 전체 백분위의 평균(B)과 성장 보정(C)을 1:1. C는 포워드 PER 대신(§12)이므로 매출 증가율과 영업이익 개선 분기 수의 백분위 평균이고, 금융(`BANK_INSURANCE`·`CAPITAL_MARKETS`)은 매출이 없어 개선 분기 수만 쓴다. 순위 비교 그룹은 같은 배수를 쓰는 기업 중 중분류, 8개 미만이면 KSIC 대분류의 모든 기업, 그래도 8개 미만이면 모든 기업이다. 남은 기업끼리만 비교하지 않는다(B10-04). 순이익 적자로 PER이 없으면 이 관점에서 제외한다. 가드: TTM 영업적자, 영업이익 감소 3분기 이상(사이클 2), 부채비율 급증(직전 결산 대비 +30%p 이상이면서 1.5배 이상, 사이클은 +20%p·1.3배, 금융 제외). |
| 수익성·건전성 | 일반·사이클: 수준(ROIC·영업이익률 5년) 40, 안정성(흑자 연수·이익률 변동폭) 30, 건전성(부채비율·이자보상배율) 20, 현금 질(CFO/순이익·FCF 흑자 연수) 10. 건전성·현금 질은 있는 지표만 평균하고 둘 다 없으면 그 항목을 빼고 가중치를 다시 나눈 뒤 `NO_*_METRIC`으로 표시한다. 가드: CFO 2년 연속 적자, 이자보상배율 1 미만. 은행·보험·증권·자본시장·지주: ROE 5년 평균 40, 순이익 흑자 연수·ROE 변동폭 30. 순이익/영업이익 1.5 초과는 일회성 의심 표시(지주는 지분법이익이 매년 영업외로 잡혀 표시하지 않음). |
| 실적 개선 | 영업이익률 변화·매출 증가율·개선 분기 수 균등. TTM 영업적자이고 흑자 분기 2개 미만이면 제외, 흑자 분기 2개 이상이면 `TURNAROUND` 표시. 사이클은 영업이익률 5년 백분위와 함께 표시. |
| 배분 | 지난주 후보 중 공통 제외·데이터 실패가 아닌 기업을 먼저 넣는다. 남은 자리는 저평가→수익성→실적 개선 순환으로 한 곳씩 뽑아 최대한 균등하게 하고(남는 자리는 저평가부터), 이미 뽑힌 기업은 건너뛴다. 업종 상한은 §12 "업종당 상한(관점당 3개)"에 따라 **세 관점 각각** DART 중분류당 3개다. 소진된 관점의 차례는 다른 관점이 채운다. |
| 동률·결측·부족 | 점수 동률은 기업 ID 오름차순. 백분위는 같은 값에 평균 순위를 준다. 관점의 필수 지표가 `null`이면 그 관점에서만 `MISSING:*`로 제외하고 0이나 추정값을 넣지 않는다. 적격이 30개 미만이면 전부 등록하고 부족 수와 사유를 기록한다. 적격이지만 모든 관점에서 업종 상한에 걸려 빠진 기업이 있으면 그 수도 사유에 남긴다. |

### 선별 기록 (B09-04)

`evaluation_weekly_plan.screening` 하나로 그 주의 선별을 복원한다. 새 테이블이나 마이그레이션은 없고, 이전 주차의 기록에는 아래 항목이 없다. 순위와 점수는 관리자용이며 Small·Large 요청, 리포트, 채널 글에 넣지 않는다.

| 항목 | 내용 |
| --- | --- |
| `ruleVersion` | 선별 규칙 버전(`WeeklyScreening.RULE_VERSION`). 선별 결과가 달라질 수 있는 변경마다 올린다. |
| `tieBreak` | 점수 동률 처리. `COMPANY_ID_ASC`는 기업 ID 오름차순이다. |
| `previousCandidates.input` | 선별에 넣은 지난주 후보(입력 순서). `included`·`excluded`는 처리 결과다. |
| `industryCapSkippedCompanies` | 관점·업종별로 상한 때문에 건너뛴 기업 ID(순위 순). `industryCapSkips`는 그 건수다. |
| `companies[]` | 응답에 있던 모든 기업의 이름, `companyType`, `industryDivision`, `zeroVolumeDays5`, 받은 지표 전체(`metrics`, 결측은 `null`)와 관점별 기록(`perspectives`) |
| `companies[].perspectives.*` | `eligible`, `rank`, `score`, 구성 점수 `components`, 비교군 이름과 크기 `peerGroups`. 부적격 사유는 `commonExclusions`·`perspectiveExclusions`에 있다. |

- 복원은 저장된 `score`로 순위를 다시 세우는 방법이 기준이다(`ScreeningRecordTest.restoreFromScores`). 규칙 버전 2까지의 기록은 지표부터 다시 계산하면 실적 개선 점수의 마지막 자리가 달라져 동률에 가까운 기업의 순위가 바뀔 수 있다. 버전 3부터는 다시 계산해도 같은 점수가 나온다.
- 크기: 가상 기업 350곳 기준 약 0.67MB(UTF-8 JSON)다. 소수 자릿수가 긴 난수 지표로 잰 값이다.

#### 선별 규칙 버전

| `ruleVersion` | 바뀐 것 |
| --- | --- |
| 없음 | B09-04 이전 기록. 규칙은 버전 1과 같다. |
| `1` | 버전 기록 시작(B09-04) |
| `2` | 저평가 비교군 수정(B10-04 1단계). 작은 업종을 남은 기업끼리가 아니라 대분류 전체 또는 같은 배수의 모든 기업과 비교한다. |
| `3` | 구성 백분위를 지표 이름 순으로 더한다(B10-09, R13). 버전 2까지는 실적 개선 점수의 마지막 자리와 동률에 가까운 순위가 JVM 실행마다 달라질 수 있었다. |
| `4` | 관점 점수를 소수 12자리로 반올림해 저장하고 비교한다(B10-04). 버전 3까지는 평균이 같아도 더한 값에 따라 마지막 자리가 달라 동률의 기업 ID 순서가 적용되지 않을 때가 있었다. |

### 시작값과 조정 계획 (2026-12-11)

아래 규칙은 결정 기록 §12의 방향(입구로서 놓치지 않기, 가치 함정 경계, 지속성, 업종 독점 방지)과 대조해 **시작값으로 확정**했다. 결정 기록에 수치가 없던 값이므로 첫 350개 실측 결과를 본 뒤 조정할 예정이다(§12 "실제 350개 결과를 보고 조정"). 조정 근거는 `evaluation_weekly_plan.screening`의 관점별 제외 사유·상한 건너뜀·부족 기록이다.

| # | 규칙 | 시작값 | 실측에서 볼 것 |
| --- | --- | --- | --- |
| B2 | 순이익 적자 기업 | 저평가 관점에서 제외 | `MISSING:PER` 기업 수. 많으면 적자 일반 기업끼리 PBR로 비교 |
| B3 | 성장 보정 | 매출 증가율 + 개선 분기 수 (금융은 개선 분기 수) | 실적 개선 관점과의 중복 정도 |
| B4 | 가치 함정 가드 | 감소 3분기(사이클 2), 부채비율 +30%p·1.5배(사이클 +20%p·1.3배), 금융 예외 | 가드별 제외 수와 제외된 기업의 실제 사유 |
| B5 | 일회성 의심 표시 | 순이익/영업이익 1.5 초과, 지주 제외 | 표시 비율 |
| B6 | 건전성·현금 질 결측 | 그 항목을 빼고 가중치 재분배 | `NO_HEALTH_METRIC` 비율. 이자 지급 없음과 값 없음이 나뉘면 무차입을 건전성에 반영 |
| B7 | 지주 경로 | 저평가 PBR, 수익성 ROE (금융과 같음) | 중분류 64에서 금융지주와 지주가 상한을 다투는지 |
| B8 | 작은 업종 | 중분류 → KSIC 대분류 → 전체 | 대분류로 합쳐진 기업 수. A06 사업 부문 라벨 뒤 교체 |
| B9 | 업종 상한 | 세 관점 각각 중분류당 3개 | 관점별 상한 건너뜀 수 |
| B10 | 남는 자리 | 저평가 → 수익성 → 실적 개선 순환 | 관점별 실제 배분 |

### B02-02 미확정·연결 대기

- **지난주 후보 출처**: B04에서 연결했다. `PreviousWeekCandidates`는 직전 배치의 게시 확정 기록(V8)이 `CANDIDATES`이면 그 후보 기업을 돌려준다. 텔레그램 게시 결과와 무관하다(결정 기록 30절). 선별 로직의 포함·제외 사유 기록은 테스트로 검증했다.
- **선별 결과의 평가 입력 전달**(§12): 기업 유형만 Small 요청의 `screeningContext.companyType`으로 보낸다(B09-03). 최초 접수와 재평가가 모두 선별 기록의 `companies[].companyType`을 읽어 같은 값을 보낸다. 유형을 모르거나 B09-04 이전 기록이면 필드를 넣지 않는다. 점수·순위·경고는 `screening` 기록에만 남긴다.
- **조회 시간**: 데이터 서비스 배치 조회의 읽기 제한은 2분이다. 350개 실측 시간은 미확인이다.
- **실제 30개 인수**: KRX 값이 있는 실제 350개 응답과 공유 환경 연결은 M1 통합 검증에서 확인한다.

## B02-01 주간 실행

평가 서비스의 Spring 스케줄은 매주 일요일 09:00 KST에 실행된다. 평가를 시작하려면 선별 단계에서 내부 `EvaluationBatchStore.stageWeeklyPlan`에 토요일 09:00 KST 마감과 확정 거래일, 배치 승인 조건 및 선별한 기업 ID를 등록해야 한다. 등록된 계획을 평가 스키마에서 한 번만 점유하고, 스냅샷 확보에 성공한 대상의 Small 작업을 접수한다. 계획이 없으면 같은 실행에서 B02-02 선별로 등록을 시도하고, 선별이 실패하면 스냅샷·워커 호출 없이 종료한다.

점유 이력은 스냅샷 생성이나 작업의 성공을 뜻하지 않는다. 일부 스냅샷만 확보한 경우 확인된 대상만 접수한다. 실행 중 중단되면 평가 이력과 Processor 접수 상태를 확인한 뒤 복구 여부를 판단한다. 재기동 시 지난 주간 실행을 자동으로 보충하지 않는다. 실제 데이터 서비스 응답으로의 선별과 실제 Processor 실행은 통합 검증에 남아 있다. 정시 게시 확정은 B03·B04 인계 후 검증한다.

## B02-03 스냅샷 → Small 병렬 → Large 선정

일요일 실행은 점유 → 스냅샷 확보(`POST /v1/snapshots`) → 기업별 `snapshotId` 고정과 Small 병렬 접수 → Small 작업 수집 → Large 접수 순으로 이어진다(`WeeklyEvaluationScheduler.dispatch`, `WeeklyEvaluationRunner.selectAfterSmall`). Small 작업은 `publicationCutoff - evaluation.large-margin`(기본 3시간, 월요일 06:00 KST)까지 `evaluation.small-poll-interval`(기본 10초) 간격으로 조회한다. 첫 선정이므로 기대 선정 ID는 없고 새 `selectionId`(`SEL-` + UUID)로 `beginSelection` 후 접수한다.

| 기업 상태 | Large 항목 |
| --- | --- |
| 스냅샷 실패, 또는 접수 응답을 다시 제출해도 받지 못함(`jobId` 없음) | `NOT_EVALUATED`, 기대 ID `null` |
| 마감까지 `QUEUED`·`RUNNING`, 또는 조회 실패 | `NOT_EVALUATED`, 고정된 평가·스냅샷 ID 유지 |
| `FAILED`(아래 자동 재평가도 실패) | `FAILED`, 현재 시도의 ID 유지 |
| `COMPLETED`이고 검증 통과 | `COMPLETED` + `evaluation`(Small 결과) |
| `COMPLETED`이고 검증 실패 | `COMPLETED` + `evaluation: null` + `reviewReason`(Large가 `REVIEW_REQUIRED`로 집계) |

- 검증(`SmallResultCheck`): 기업·평가 ID와 `meta` 일치, 응답 `snapshotId`와 배치에 고정된 스냅샷의 일치, 승인 조건 점검 ID와 배치 승인 목록의 일치, 근거 `references`의 `sourceId`가 `sources[]`에 있고 `path`가 스냅샷 안에서 해석되며 `path`와 같거나 그 상위인 가장 긴 `fieldSources` 키가 그 `sourceId`를 가리키는지(examples README "근거 경로에서 출처 찾기"). 고정 스냅샷을 조회하지 못해도 재검토로 보낸다. 공통 지표 상태, STRICT 시점 상태, 출처 가용 시점은 B03-02에서 더했다(아래).
- 항목 순서는 계획의 기업 순서다. 완료한 Small이 하나도 없으면 Large를 부르지 않는다. 수집 중 기업의 Small 시도가 바뀌었으면(복구) 선정을 중단한다.
- 실행 스레드는 수집 마감까지 대기한다(주간 작업 하나뿐인 스케줄러).

### 검증 (2026-12-11, 기준 7c5e999)

- 단위·계약 회귀: `WeeklyEvaluationSelectionTest` 6건(정상, 기업별 부분 실패 5종, 스냅샷 ID 불일치·근거 연결 실패의 `reviewReason`, 고정 스냅샷 조회 실패, Small 완료 0건, 수집 중 시도 교체)과 `SmallResultCheckTest` 6건. 실제 스냅샷 표본은 architecture `origin/main` 3017ee5의 `snapshot-real-005930.json`·`snapshot-real-105560.json`을 `src/test/resources/snapshot/`에 복사했다.
- 로컬 격리 연동(`WeeklyEvaluationLiveTest`): 인계받은 버전이 아니라 로컬 체크아웃으로 실행했다. 이 브랜치로 빌드한 data-service와 로컬 Processor 7586bd4(가짜 모델)를 일회용 PostgreSQL 19에 붙였다. 2026-W49 배치(005930, 105560, 미수집 999999)에서 data-service가 두 스냅샷의 기존 ID와 999999의 `failed`를 돌려줬다. Small 두 건은 202·`jobId` 접수 후 `COMPLETED`였고, 결과의 `snapshotId`가 고정 ID와 일치했다. 같은 `evaluationId`로 다시 제출하면 같은 `jobId`가 돌아왔다. Large는 `COMPLETED`, `PARTIAL`이었다(total 3, compared 2, notEvaluated 1, reviewRequired 0). Processor `jobs` 테이블도 Small 2건, Large 1건으로 Backend 기록과 일치했다.
- 실행 결과: `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 70건 통과, 실패 0, 스킵 0(PostgreSQL 이력 4건과 로컬 격리 연동 1건 포함).
- 판정: 코드와 로컬 회귀는 통과했다. 스냅샷은 실제 수집 결과가 아니라 표본을 DB에 넣어 썼고, Processor 버전·주소·역할은 인계받지 않았다. 따라서 B02-03 체크는 아래 인계를 받아 같은 테스트를 다시 통과할 때 완료로 판정한다.

### 로컬 격리 연동 테스트 준비

위 PostgreSQL 이력 테스트의 일회용 컨테이너에 `data_b02_live`와 `processor_b02_live` DB를 더 만든다. Processor DB에는 `V001__processor_jobs.sql`과 런타임 전용 역할의 권한(Processor README)을 적용한다. data-service bootJar를 `SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:55432/data_b02_live?currentSchema=data`, `SERVER_ADDRESS=127.0.0.1`, `SERVER_PORT=18081`로 실행한다. 기동 후 두 표본을 `data.snapshot`에 넣는다. 실제 수집 스냅샷을 받으면 표본 대신 그것을 쓴다. Processor는 `PROCESSOR_DATABASE_URL`(런타임 역할)로 `uvicorn main:app --host 127.0.0.1 --port 18000`을 실행한다. `B02_LIVE_DATA_URL=http://127.0.0.1:18081`, `B02_LIVE_PROCESSOR_URL=http://127.0.0.1:18000`과 위 `B02_TEST_JDBC_*`를 설정하고 같은 Gradle 명령을 실행한다. 두 URL은 `127.0.0.1`만 허용한다.

## B02-04 첫 스냅샷 보존, 새 평가·선정 ID, 내부 기록

- **첫 스냅샷 보존**: 첫 Small 접수에 쓴 `snapshotId`를 기업별로 고정한다(`pinSmall`, B02-01). 복구와 재선정도 같은 스냅샷을 쓴다.
- **새 평가 ID**: `recoverSmall`은 현재 Small 작업이 `FAILED`인 것을 Processor에서 확인한 뒤에만 복구한다. 실패한 시도의 오류를 먼저 기록하고, 새 `evaluationId`로 같은 스냅샷에서 다시 접수한다.
- **새 선정 ID**: `reselect`는 같은 배치에서 계획 기업, 고정 스냅샷, 기업별 현재 Small 시도로 Large 항목을 다시 만든다. 기대 선정 ID를 넘겨 새 `selectionId`로 접수하고, 현재 선정 포인터는 compare-and-set으로만 바뀐다. Small 작업은 한 번만 조회하고 끝나지 않은 기업은 `NOT_EVALUATED`다. 호출 경로(관리자 API 등)는 B07에서 정한다.
- **내부 기록(V4)**: Small·Large 시도마다 종료 상태(`COMPLETED`+결과 또는 `FAILED`+오류), Small의 `reviewReason`, 저장 시각(`recorded_at`)을 한 번만 쓴다. 같은 상태를 다시 쓰면 무시하고, 다른 상태로 덮어쓰려 하면 거부한다. Large 요청 본문 전체(`request`)와 시작 시각(`began_at`)도 저장한다. 대체된 이전 시도의 늦은 결과도 같은 방식으로 기록한다.
- **정시 판정**: `currentSelectionRecordedBy(batchId, 월 09:00)`는 정시에 현재였던 선정(그 시각까지 시작한 시도 중 가장 늦은 것)이 정시까지 `COMPLETED`로 저장된 경우에만 돌려준다. 정시와 같은 시각에 저장된 결과는 포함한다. 대체된 시도, 정시 이후 저장된 결과, 정시 이후 시작한 재선정은 `selectionHistory`·`smallHistory`의 내부 기록에만 남는다. 결과 검증(B03)과 게시 확정(B04)은 이 판정 위에 더한다.
- **주간 실행**: Large 접수 뒤 결과를 월 09:00 + `evaluation.late-record-window`(기본 24시간)까지 기다려 기록한다. 정시 뒤 저장되면 로그에 "after the publication cutoff"로 남는다.

### 검증 (2026-12-11, 기준 25b87c4)

- `WeeklyEvaluationHistoryTest` 8건: 수집 중 종료한 Small 기록(완료·재검토 사유·실패, 미완료는 기록 안 함), 복구 순서(실패 확인 → 실패 기록 → 새 ID → 같은 스냅샷 접수), 재선정(계획·현재 시도·새 선정 ID·기대 선정 ID), 정시 이후 Large 결과의 기록 시각, 기록 기간 안에 끝나지 않은 Large, 다른 선정의 결과 거부, 미접수 선정, 종료 결과 형식.
- `EvaluationBatchStorePostgresTest` 3건 추가(총 7건): Small 결과의 한 번 쓰기와 대체된 시도의 기록, 정시와 같은 시각의 저장 포함 및 정시 뒤 재선정이 정시 판정을 바꾸지 않음, 대체된 시도의 늦은 결과와 정시 1초 뒤 저장된 현재 결과가 모두 정시 판정에서 빠짐.
- 로컬 격리 연동(`WeeklyEvaluationLiveTest`, 인계받은 버전 아님): B02-03 실행에 이어 두 Small 결과와 Large 결과가 정시 전에 기록되고, 정시 판정이 그 선정을 돌려줬다. 로컬 Processor 7586bd4로 재선정해 새 `selectionId`와 새 Large 작업이 접수·완료됐고, 이전 선정은 `current=false`로 기록에 남았다. Processor `jobs`는 Small 4건, Large 3건이며 모두 요청 ID가 달랐다(중복 작업 없음).
- 실행 결과: `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 81건 통과, 실패 0, 스킵 0.
- 실제 Processor에서 Small 복구는 관찰하지 못했다. 가짜 모델이 실패를 내지 않기 때문이며, 복구는 단위·PostgreSQL 테스트로만 확인했다.

## 실패한 작업의 자동 재시도 (2026-12-20)

실패한 기업이 있으면 배치가 `PARTIAL`이 되고 비교 범위가 줄거나 게시가 막히므로, 주간 실행(예약·수동)이 실패한 작업을 한 번씩만 다시 시도한다. 재시도 뒤에도 빠진 기업이 있으면 아래 "일부 기업이 빠진 주의 게시" 기준으로 판단한다.

| 경우 | 동작 |
| --- | --- |
| Small·Large 접수 응답 없음 | 같은 `evaluationId`·`selectionId`로 한 번 다시 제출. 워커가 기존 작업을 돌려주므로 중복 작업이 없다 |
| Small `FAILED` | 실패를 기록하고 같은 스냅샷, 새 `evaluationId`로 한 번 재평가(`recoverSmall`). 또 실패하면 `FAILED`로 Large에 보낸다 |
| Large `FAILED` | 같은 항목, 새 `selectionId`로 한 번 재선정(`reselectFailed`) |
| `INPUT_INVALID` | 같은 입력이면 다시 실패하므로 재시도하지 않는다 |

- 재시도 전 `evaluation.retry-delay`(기본 5분)를 기다린다. 남은 시간이 그보다 짧으면 재시도하지 않는다.
- 첫 Small 작업은 수집 시간의 절반까지만 기다린 뒤 재평가를 시작한다. 그때까지 안 끝난 작업은 수집 마감까지 계속 기다린다.
- `LLM_RESULT_LOST`는 모델이 이미 처리했을 수 있어 재평가하면 크레딧이 두 번 들 수 있다.
- 스냅샷을 만들지 못한 기업, 마감까지 안 끝난 작업, `REVIEW_REQUIRED`, 검산에서 막힌 선정, 실행 중 서비스 재시작은 자동 재시도 대상이 아니다.
- 검증: `WeeklyEvaluationRecoveryTest`, `WeeklyEvaluationSchedulerTest`, `EvaluationBatchStorePostgresTest`(Small 실패 → 재평가 → Large 실패 → 재선정이 정시 판정까지 이어지고 실패 기록이 남음).

## B02 후속 작업: 인계와 결정 대기 (2026-12-11 기준)

홈 서버 구축과 세부 결정은 아직 끝나지 않았다. 아래 항목은 B02 체크를 완료로 판정하거나 기본값을 확정하는 데 필요하다. B02-04와 B03의 로컬 개발·회귀는 이 항목들 없이 진행할 수 있다.

### 팀원 A에게 받을 인계

| # | 항목 | 받을 내용 | 필요한 곳 | 시점 |
| --- | --- | --- | --- | --- |
| 1 | 실제 수집 스냅샷 | 실제 수집으로 만든 배치 하나(`asOf`·`priceDate`)의 기업별 `snapshotId`. 수집 실패 기업과 사유, data-service 커밋 | B02-03 완료 판정(위 로컬 연동 테스트를 표본 대신 이것으로 재실행) | 수집 키는 확인됨. 12/19 이전 주간 배치로도 가능 |
| 2 | Processor 인계 | 사용할 Processor 커밋, 평가 서비스가 쓸 `PROCESSOR_URL`, V001 적용 여부, 런타임 전용 역할과 `PROCESSOR_DATABASE_URL` 주입 방식(값은 기록하지 않음) | B02 완료 판정, M1 | M1(12/18) 전 |
| 3 | 홈 서버 실행 환경 | 서비스 구성(Compose 등), 평가 서비스 배포 방식과 버전, DB·비밀 주입, 시각대(KST 스케줄), B가 결과·로그를 확인할 방법 | 실제 주간 실행, M1 실제 시연 증거 | **12/19(토) 09:00 수집과 12/20(일) 09:00 평가 전.** 늦으면 그 주 실제 실행 증거를 놓친다 |

### 결정 대기 (이번 구현의 잠정값)

| # | 결정 | 잠정값 | 바꾸면 영향 | 누구와 |
| --- | --- | --- | --- | --- |
| 1 | Small 수집 마감 | 월요일 09:00 − `evaluation.large-margin`(3시간) = 월 06:00 KST | 실제 모델의 Small·Large 소요 시간에 맞춰 조정. 짧으면 미완료 기업이 `NOT_EVALUATED`가 되고, 10%를 넘으면 게시가 막힌다 | 실제 모델(Q02) 확정 뒤 Processor 담당 |
| 2 | Small 조회 간격 | `evaluation.small-poll-interval` 10초 | 운영 부하만 바뀐다 | 홈 서버 구성 뒤 |
| 3 | 접수 응답이 없던 Small | **2026-12-20 변경(팀원 B)**: 같은 `evaluationId`로 한 번 다시 제출한다. 팀에 공유할 것 | 같은 `evaluationId` 재제출은 Processor가 기존 작업을 돌려주므로 중복 작업은 생기지 않는다. 다만 "결과가 불명확한 외부 처리는 상태 확인 전 다시 제출하지 않는다"는 원칙과 맞춰야 해서 팀 결정으로 남긴다 | 팀 결정, B07 관리자 |
| 4 | 마감까지 끝나지 않은 Small | `NOT_EVALUATED`(고정 ID 유지) → 배치는 PARTIAL | 평가를 마친 기업이 90% 이상이고 검증된 후보가 있으면 게시한다(결정 기록 47절). 보류된 주를 내부 기록으로만 남길지, 관리자 재선정으로 이어갈지 정해야 한다 | B04 게시 경계, B07 관리자 |
| 5 | 완료한 Small이 0건 | Large를 부르지 않고 기록만 남긴다 | 선정 결과가 없는 배치를 알림에서 어떻게 다룰지(공지 없음 또는 별도 안내) | B04 |
| 6 | Large 요청 본문 보존 | **B02-04에서 해결**: 요청 본문 전체와 시작 시각을 저장한다 | — | — |
| 7 | 근거 검증 범위 | ID·`meta`·스냅샷·승인 조건·근거 경로 연결까지. 값·기간·단위·산식·가용 시점은 미검증 | 미검증 문서도 Large에 전달된다. 게시 전 검산은 B03-02에서 한다 | B03-02에서 해소(아래) |
| 8 | 스케줄러 스레드 점유 | **2026-12-11 결정: 스케줄러 스레드 2개**(`spring.task.scheduling.pool.size: 2`). 일요일 실행이 Small·Large 결과를 기다리는 동안(최대 화 09:00)에도 다른 예약 작업(월 09:00 게시 등)이 돈다. `SchedulerPoolTest`로 확인 | 기다리는 상태는 메모리에만 있어, 일요일~월요일 사이 평가 서비스가 재시작되면 조회가 이어지지 않고 Large도 보내지 않는다(계획은 이미 점유돼 재실행 안 됨). DB 기준 주기 조회는 일정상 미루고 이 위험을 감수한다. 재시작되면 운영자가 `reselect`로 이어간다 | 재시작 대응은 B07 관리자 경로와 함께 |

### 그 밖의 연결 대기

- **Small 병렬 실행(Processor)**: 평가 서비스는 Small을 동시에 접수·조회하지만, Processor가 작업을 한 건씩 실행해 30건이 차례로 처리됐다. 2026-12-11에 Processor 쪽을 동시 최대 5건(`PROCESSOR_CONCURRENCY`, 1~5)으로 바꾸고 검증했다. 홈 서버에 반영하려면 Processor 인계(위 2번)에 이 버전이 포함돼야 한다. 실제 모델의 호출 한도를 확인한 뒤 값을 조정한다.

- **Large 결과의 검증·저장**: 이 단계는 접수와 `jobId` 저장까지다. 집계 재계산·저장·게시 판단은 B03·B04에서 한다.

## B03-01 Small·Large 결과 분리 저장과 불변 이력

결정 기록의 "Small 잠정 평가와 Large 최종 판단은 구분 저장", 시스템 구조의 "평가 기록은 변경 불가로 저장"·"정상 후보 0개와 평가 실패를 구분해 저장", 운영 API §1의 "완료한 이전 시도가 현재 시도를 덮어쓰지 않게 한다"를 평가 스키마(V5)에 반영했다. 기준 architecture `origin/main` b645b09.

| 기록 | 저장 위치 | 내용 |
| --- | --- | --- |
| Small 평가(기업·시도별) | `evaluation_batch_small_attempt` | 시도마다 `snapshot_id`를 함께 저장한다. 값은 배치 대상에 고정된 스냅샷에서 복사하므로 복구한 시도도 같은 스냅샷이다. 원문 `result`/`error`와 함께 워커가 보고한 잠정 판단 `comparability_status`·`time_status`를 따로 둔다. |
| Large 선정(배치 시도별) | `evaluation_batch_selection` | 원문 `result`/`error`와 워커가 보고한 `completion`·`batch_result`. 정상 후보 0개(`COMPLETED`+`NO_CANDIDATES_AMONG_COMPARED`)와 선정 실패(`FAILED`+`error`)가 다른 행 상태로 남는다. |
| Large 기업별 최종 판단 | `evaluation_selection_entry` (신규) | 선정 시작 때 요청 항목 순서대로 기업·`runStatus`·기대 평가 ID·기대 스냅샷 ID·`reviewReason`을 쓴다. 결과를 기록할 때 `verdicts`(CANDIDATE·NOT_APPLICABLE)와 `notCompared`(6개 상태)에서 기업별 `outcome`·사유를 한 번 쓴다. |

- **스냅샷 참조**: 선정 항목의 (기업, 평가 ID, 스냅샷 ID)는 같은 배치의 Small 시도 (기업, 평가 ID, 스냅샷 ID)를 외래 키로 가리킨다. 다른 기업의 시도나 고정되지 않은 스냅샷을 가리키는 선정은 저장되지 않고, 그 선정 시작은 전체가 취소된다.
- **기업별 판단 분리 조건**(`SelectionOutcomes`): Large 결과가 요청의 모든 기업을 정확히 한 번, 그 항목의 평가 ID로(`notCompared`는 `null` 허용) 다루고 판정·상태와 `completion`·`batchResult`가 계약 값일 때만 기업별 `outcome`을 쓴다. 아니면 원문은 저장하고 `outcome_issue`에 첫 사유를 남기며 기업별 `outcome`은 비워 둔다. 집계·후보 상한·`publishable`·`normalZeroCandidates` 재계산과 핵심 근거 검산은 B03-02에서 한다(아래).
- **불변 이력(DB 트리거)**: 배치·대상·Small 시도·선정·선정 항목은 삭제·`TRUNCATE`할 수 없다. 식별자, 배치 입력, 고정 스냅샷, 선정 요청·시작 시각, 선정 항목의 입력은 바꿀 수 없다. `job_id`와 종료 결과(및 함께 쓰는 잠정 판단·`completion`·`batch_result`·`outcome_issue`, 기업별 `outcome`)는 비어 있을 때 한 번만 쓴다. 움직일 수 있는 값은 현재 시도 포인터(대상의 `evaluation_id`, 배치의 `current_selection_id`)뿐이다. 재평가·재선정은 새 행을 추가한다.
- **조회**(`EvaluationBatchStore`): `smallHistory`(스냅샷·잠정 판단 포함), `smallResult(evaluationId)`, `selectionHistory`(보고된 `completion`·`batchResult`·`outcome_issue` 포함), `selectionEntries(selectionId)`, `selectionResult(selectionId)`. 이전·현재 시도 모두 조회된다. 외부 API는 B03-03 이후에 정한다.

### 검증 (2026-12-11, 기준 ee5ecd9 + 작업 트리, main 92860c9 병합 후 재실행)

- `EvaluationBatchStorePostgresTest` 4건 추가(총 11건): Small·Large 분리 저장과 기업별 스냅샷 참조·최종 판단, 재평가(새 평가 ID·같은 스냅샷)와 재선정 두 번(정상 0개, 실패) 뒤 이전 Small·선정·선정 항목 행이 바이트 단위로 같음, 직접 SQL의 수정·삭제·`TRUNCATE` 17종, 다른 기업의 Small 시도를 가리키는 항목 삽입, 잘못된 스냅샷을 가리키는 선정 시작이 모두 거부되고 전체 기록이 그대로임, 항목과 맞지 않는 Large 결과는 원문과 사유만 저장됨.
- `SelectionOutcomesTest` 2건: 기업별 판단 분리와 누락·중복·요청 밖 기업·다른 평가 ID·평가 없는 비교·계약 밖 값의 거부.
- 기존 B02 Postgres 테스트의 선정 요청 표본은 실제 요청 형식(`EvaluationBatch.selectionRequest`)으로 바꿨다. 선정 시작에 `entries`가 필요해졌기 때문이며 기대값은 바꾸지 않았다.
- 실행 결과: 일회용 PostgreSQL 19에서 `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 88건 중 87건 통과, 실패 0, 스킵 1(로컬 Processor 연동 테스트 `WeeklyEvaluationLiveTest`, 이번에는 data-service·Processor를 띄우지 않음).
- main 92860c9 병합(fast-forward) 후 재실행: `:evaluation-service:test :evaluation-service:bootJar :data-service:test :data-service:bootJar --rerun-tasks` 종료 코드 0. 평가 서비스 88건 중 87건 통과·스킵 1(같은 연동 테스트), PostgreSQL 이력 11건 스킵 0. data-service 72건 통과.
- 로컬 격리 연동(`WeeklyEvaluationLiveTest`, 인계받은 버전 아님): 위 B02-03 준비대로 일회용 PostgreSQL 19에 이 작업 트리(main 92860c9 + B03-01)로 빌드한 data-service와 로컬 Processor 601104f(가짜 모델, 런타임 전용 역할)를 붙였다. 2026-W49 배치(005930, 105560, 미수집 999999)에서 Small 기록은 고정 스냅샷 ID와 잠정 판단(`COMPARABLE`·`VERIFIED`)을 가졌다. 첫 선정(`PARTIAL`·`SELECTED`)은 `outcome_issue` 없이 기업별로 CANDIDATE 2곳과 999999의 NOT_EVALUATED(평가·스냅샷 ID 없음)로 나뉘었다. 재선정 뒤에도 첫 선정의 항목·결과는 같았고, 재선정은 자기 항목과 판단을 따로 가졌다. Processor `jobs`는 Small 2건, Large 2건이며 요청 ID가 모두 달랐다.
- 연동 포함 실행 결과: `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 88건 통과, 실패 0, 스킵 0.

## B03-02 핵심 근거·산식·Large 집계와 게시 플래그 검산

기준 architecture `origin/main` e6a3998: 결정 기록 §27(Q1–Q6), 평가 입출력 계약 v2 §5·§6, EvaluationEngine API §2–§4, 스냅샷 스키마 v2 §2. 워커가 보고한 값을 그대로 믿지 않고 평가 서비스가 다시 확인한다. 확인하지 못한 결과는 게시하지 않는다.

### Large 전: Small 결과 검사 추가(`SmallResultCheck`)

B02-03의 ID·스냅샷·승인 조건·근거 경로 검사에 다음을 더했다. 하나라도 어긋나면 그 기업은 `evaluation: null`과 `reviewReason`으로 Large에 가고, Large가 `REVIEW_REQUIRED`로 집계한다.

- **공통 지표**: PER·PBR·ROE·FCF_YIELD가 각각 정확히 한 번 있다. `NOT_AVAILABLE`이면 값이 없고 사유(`method`)가 있다. 아니면 유한한 숫자, 단위(PER·PBR `배`, ROE·FCF `%`), 기간, 근거 ID가 있고 인용한 근거가 근거 목록에 있다.
- **시점 상태**: 배치는 STRICT이므로 `COMPARABLE`이면 `timeStatus`가 `VERIFIED`여야 한다.
- **가용 시점**: 근거가 가리키는 출처마다 `versionId`, `availability.method`(`SOURCE_RECORD`·`ARCHIVED_RESPONSE`), 배치 `asOf` 이전의 `availableBy`가 있다. `DERIVED` 출처는 `inputSourceIds`의 모든 입력이 같은 조건을 만족해야 한다.

### Large 후: 선정 결과 검산(`SelectionVerification`)

Large가 `COMPLETED`이면 저장된 선정 요청과 결과를 대조해 두 플래그를 다시 계산한다. 문제가 하나라도 있으면 두 플래그는 `false`다. 검산에서 막힌 결과는 자동 재선정하지 않고 사유를 기록한다(자동 재선정은 Large 작업이 `FAILED`일 때만).

| 검사 | 내용 |
| --- | --- |
| 기업별 판정 | 요청 항목이 허용하는 판정만 인정한다. `FAILED`·`NOT_EVALUATED` 항목은 같은 상태, 검증하지 못한 문서(`evaluation: null`)는 `REVIEW_REQUIRED`, 판정(CANDIDATE·NOT_APPLICABLE)은 Small이 `COMPARABLE`일 때만, 그 밖에는 Small 비교 상태 그대로 또는 `REVIEW_REQUIRED` |
| 집계 | 기업별 판정으로 9개 집계를 다시 세어 Large의 `counts`와 비교한다 |
| 후보 | 0–3곳, `candidates`가 CANDIDATE 판정 기업과 같고 각 평가 ID가 요청과 같다 |
| 범위·결과 | `failed + notEvaluated + reviewRequired = 0`이면 FULL, 아니면 PARTIAL. 선정 1곳 이상 SELECTED, 비교 1곳 이상 NO_CANDIDATES_AMONG_COMPARED, 아니면 NO_COMPARABLE |
| 게시 플래그 | 이 서비스의 `publishable` = STRICT·선정 1–3·**평가를 마친 기업이 90% 이상**(30곳 중 27곳, 아래 "일부 기업이 빠진 주의 게시"). 워커가 보고하는 `publishable`은 계약 v2대로 FULL일 때만 참이어야 한다. `normalZeroCandidates` = STRICT·FULL·비교 ≥1·선정 0·자료 부족 0·판단 보류 0. Large의 값과 다르면 문제로 기록한다 |
| INVALID_INPUT | 후보·판정·비교 제외가 모두 비어 있고 두 플래그가 `false`인지 본다. 기업별 판정은 없다 |
| 인용 근거(Q5) | 게시 가능한 결과에서 후보의 `selectionReason`·`priceBasis`가 인용한 `[기업/Exx]`가 검증된 문서에 있고 스냅샷 출처 참조를 가진다 |
| 인용 수치(Q6, `MetricCheck`) | 후보가 인용한 근거를 `evidenceIds`로 가진 지표만 고정 스냅샷과 비교한다. 기준은 `annualMetrics` 제공값이다. 비율은 %로 바꿔 소수 둘째 자리 반올림 값이 같아야 한다. 기간·단위·범위가 다르면 문제다. 제공값이 `null`이면 같은 구성 항목으로 다시 계산한다(PER·PBR = 시가총액 ÷ FY 지배주주 순이익·기말 자본, ROE = 순이익 ÷ 기초·기말 평균 자본). 다시 계산할 수 없는데 값을 냈으면 문제다. 고정 스냅샷을 조회하지 못해도 문제다 |

- **FCF(Q1)**: data-service가 무형자산 취득을 설비투자에 넣은 뒤(backend PR #17) 산식 문구가 "유형·무형자산 취득"이 되어 비교 대상이 된다. 제공값이 `null`이면 FY 영업현금흐름 − 설비투자를 시가총액으로 나눠 다시 계산한다(음수 허용). 산식에 무형자산이 없는 이전 스냅샷(표본 포함)은 FCF 수치 비교를 건너뛴다.
- **저장(V6)**: `evaluation_batch_selection`에 `publishable`·`normal_zero_candidates`·`verification_issues`(문자열 배열)를 결과와 함께 한 번 쓴다. 문제가 있는데 플래그가 참이거나 두 플래그가 모두 참이면 DB가 거부한다. 트리거가 세 값도 다시 쓰지 못하게 막는다. B03-02 이전에 기록된 결과는 세 값이 `null`이며 게시 대상이 아니다. V5의 `selection_outcome`·`small_attempt_comparability` 검사는 상태가 비어 있을 때 결과 값을 막지 못했다(검사식이 `NULL`이면 통과). V6에서 `status IS NOT DISTINCT FROM 'COMPLETED'`로 바꿨다.
- **조회**: `selectionHistory`와 `currentSelectionRecordedBy`가 다시 계산한 두 플래그를 함께 돌려준다. 게시 판단(B04)은 Large의 플래그가 아니라 이 값을 쓴다. `selectionRequest(selectionId)`는 저장한 요청 본문을 돌려준다.

### 검증 (2026-12-11, 기준 7d97984 + 작업 트리)

- `SelectionVerificationTest` 18건(실제 삼성전자 스냅샷): Small 지표 누락·추가·단위·산출 불가 값·없는 근거, STRICT 미검증, 마감 뒤 가용 출처와 `DERIVED` 입력, 일치하는 선정, 정상 0개, 집계·플래그·`batchResult` 불일치, PARTIAL, 실행 상태와 다른 판정, 검증 실패 문서의 판정, 후보 목록 불일치와 4곳, INVALID_INPUT, ROE 10.848 통과·10.86과 비율 값 차단, 인용하지 않은 지표, 기간·범위 차이, 가려진 PER의 재계산(시가총액 4.2e14 → 9.49), 무형자산 없는 FCF 비교 제외와 반영 후 비교·재계산(9.00%), 없는 인용 근거, 스냅샷 조회 실패.
- `EvaluationBatchStorePostgresTest` 1건 추가(총 12건): 플래그·문제 저장과 조회, 저장 후 수정 3종 거부, 미완료 선정의 플래그·결과 값, 문제가 있는데 참인 플래그, 두 플래그 동시 참을 DB가 거부.
- `WeeklyEvaluationHistoryTest`: Large 결과 기록이 저장된 요청으로 검산을 거쳐 저장됨. `WeeklyEvaluationLiveTest`: 첫 선정의 검산 문제 0건, PARTIAL이라 두 플래그 `false`.
- 기존 테스트의 Small 표본(`SmallResultCheckTest.result`)에 공통 지표 네 개(`NOT_AVAILABLE`)를 넣었다. Processor 가짜 모델과 같은 형태다.
- 실행 결과: 일회용 PostgreSQL 19, 이 작업 트리로 빌드한 data-service, 로컬 Processor 6ae53bf(가짜 모델, 공통 지표 네 개, 런타임 전용 역할)로 `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 110건 통과, 실패 0, 스킵 0. Processor `jobs`는 Small 2건, Large 2건, 요청 ID가 모두 달랐다.

### B03-02 미완료·연결 대기

- **실제 모델 출력**: 가짜 모델은 지표를 모두 `NOT_AVAILABLE`로 내고 수치를 인용하지 않으므로 수치 대조는 단위 테스트로만 확인했다. 실제 Small·Large 출력으로 하는 확인은 실 LLM 연동 단계에서 한다.
- **실제 수집 스냅샷**: 표본 두 개로 확인했다. 표본의 PER·PBR·FCF 제공값은 재배포 제한으로 가려져 있고 시가총액도 없다. 실제 수집 스냅샷의 제공값으로 하는 확인은 A의 인계 뒤 M1과 함께 한다.
- **범위 문구**: 범위는 앞뒤 공백만 무시하고 정확히 같아야 한다. 프롬프트가 스냅샷의 `scope`를 그대로 옮기도록 되어 있어 이렇게 정했다. 실제 모델이 다르게 쓰면 재검토가 늘어난다.

## B03-03 리포트 토큰 발급·조회·폐기

근거: 결정 기록 "비공개 리포트 토큰은 만료 없음 + 관리자 폐기"·"비공개 리포트"(§27 표), 시스템 구조 §4-3(`/r/{무작위 토큰}`)·§4-4·§5("리포트 토큰 서명 키는 환경 변수로만"), 예시 `report-issued.json`.

| 동작 | 내용 |
| --- | --- |
| 발급 `ReportService.issue(batchId, cutoff)` | 게시 마감에 유효한 현재 선정 결과가 B03-02 검산에서 `publishable: true`일 때만 발급한다. 리포트 본문을 그때 만들어 고정 저장하고 `report-issued.json` 형태(`selectionId`·`batchId`·`reportUrl`·`issuedAt`, 내부 `reportId`)를 돌려준다. 살아 있는 링크가 있으면 새로 만들지 않고 같은 링크를 돌려준다(게시 재시도에 같은 URL) |
| 조회 `GET /v1/reports/{token}` | 살아 있는 토큰이면 발급 당시 본문과 `issuedAt`. 만료는 없다. 형식이 틀린 토큰, 없는 토큰, 폐기된 토큰은 모두 같은 `404 {"error":"REPORT_NOT_FOUND"}`. 응답에 `Cache-Control: no-store`, `X-Robots-Tag: noindex, nofollow`, `Referrer-Policy: no-referrer` |
| 폐기 `ReportService.revoke(reportId, reason)` | 사유와 시각을 한 번 기록하고 되돌릴 수 없다. 이후 `issue`는 같은 결과에 새 링크를 만든다 |

- **토큰**: 보고서 ID를 서명 키로 HMAC-SHA256한 값(base64url 43자). 키 없이는 추측할 수 없고, 같은 보고서는 언제나 같은 링크다. DB에는 토큰이 아니라 SHA-256만 저장하므로 DB 사본으로 리포트를 열 수 없다. 조회는 해시만 쓰므로 키가 없어도 된다.
- **설정**: `REPORT_TOKEN_KEY`(base64, 32바이트 이상)와 `REPORT_BASE_URL`(예 웹 진입 주소, 링크는 `{base}/r/{token}`). 둘 중 하나가 없으면 발급하지 않는다. 키를 바꾸면 이미 발급한 링크를 다시 만들 수 없으므로(조회는 계속 됨) 키는 바꾸지 않는다.
- **저장(V7, `evaluation_report`)**: 보고서 ID, 배치·선정 ID(선정 시도 외래 키), 토큰 해시, 고정 본문, 발급·폐기 시각과 폐기 사유. 선정 시도마다 살아 있는 보고서는 하나다. DB가 `publishable`이 아닌 선정의 발급, 본문·해시·발급 시각 수정, 폐기 취소·재기록, 삭제·`TRUNCATE`를 거부한다.
- **본문(`ReportBody`, 허용 필드만 복사)**: `batchId`·`selectionId`·`asOf`(평가 기준 시점)·`summary`(Large `summaryReason`)와 후보별
  - Large 설명: `selectionReason`·`priceBasis`·`businessBasis`·`keyRisks`·`nextChecks`·`shareSummary`
  - 검증된 Small 설명 `evaluation`: `method`·`priceRationale`·`assumptionImpact`와 `thesis`의 사업·재무·가설·반대 근거·확인·철회 조건
  - 당시 공통 지표 네 개, 근거 발췌(`id`·`source`·`availability`·`periodUnit`·`excerpt`·`sourceIds`)
  - 인용된 출처(`sourceId`·`kind`·`url`·`reportType`·`periodEnd`·`publishedAt`·`observationDate`·`availableBy`, 파생 출처의 입력 포함)
  - 기업명(`name`): 사전 선별 기록의 `selected[].name`. 이번에 선별 기록에 이름을 함께 저장하도록 했다. 이전 배치는 이름이 없다.
  - 넣지 않는 것: 내부 가치 범위(`valueRange`)·조건부 전망(`conditionalOutlook`, 예상 수익률), 가격 등급, 비교·시점 상태, 승인 조건 점검, 다른 기업의 판정·집계, 실행·모델 정보, 스냅샷 경로·기록 위치·버전 ID, 평가·스냅샷 ID, 선정되지 않은 기업.
- **연결**: 발급은 월요일 09:00 게시(B04 `WeeklyPublication`)가 B03-04의 `publication`을 통해 부른다. 폐기를 부르는 관리자 경로는 B07에서 정한다. 웹(`/r/{token}`)과 Gateway가 이 API를 어떻게 부르는지는 B05·Gateway와 맞춘다.

### 검증 (2026-12-11, 기준 48d32ec + 작업 트리)

- `ReportTest` 7건: 같은 보고서·같은 키의 같은 토큰, 다른 ID·키의 다른 토큰, 짧은 키·base64 아닌 키 거부와 키 없는 발급 거부, 틀린 형식 8종, 본문의 허용 필드와 내부 필드 22종 부재(실제 삼성전자 스냅샷 출처 URL·가용 시점), 검증된 문서 없는 후보 거부, 선정 없음·`publishable` false·`null`에서 발급 안 함, 엔드포인트의 200과 같은 404 두 종, 세 응답 헤더.
- `EvaluationBatchStorePostgresTest` 1건 추가(총 13건): 검산에서 막힌 선정은 서비스와 직접 SQL 모두 발급 불가, 재선정 결과 발급, 재발급 시 같은 링크, 5년 뒤에도 같은 본문, 변조·없는 토큰 거부, DB에 토큰 문자열 없음, 수정·삭제·`TRUNCATE` 6종 거부, 폐기 후 거부·재폐기 불가·폐기 취소 거부, 재발급의 새 링크와 이전 링크 거부, 이력에 두 보고서와 폐기 사유.
- `WeeklyScreeningPlannerTest`: 선별 기록의 `selected[].name`.
- 실행 결과: 일회용 PostgreSQL 19, 이 작업 트리로 빌드한 data-service, 로컬 Processor 6ae53bf로 `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0, 118건 통과, 실패 0, 스킵 0.

### B03-03 결정이 필요한 점

- **이용자 응답 필드**: 위 본문은 결정 기록·시스템 구조의 포함·제외 범위로 만든 제안이다. 화면에 보일 필드와 이름은 B05(웹 비공개 영역)에서 확정한다. 바뀌면 이후 발급분부터 적용되고, 이미 발급한 본문은 그대로다.
- **`summary`와 `boundary`**: Large의 배치 요약(`summaryReason`)은 넣고 경계 문구(`boundary`)는 뺐다. 고지 문구는 웹과 알림이 붙인다.

## B03-04 알림·웹에 같은 선정 ID·리포트 연결 예시 인계

2026-12-11 결정(architecture 결정 기록 28절): 게시 요청에 후보별 요약을 담고, 알림 서비스는 평가 서비스를 다시 읽지 않는다. 리포트 응답은 제안안으로 인계한다.

- **게시 요청 만들기**(`ReportService.publication(batchId, cutoff)`, `PublicationRequest`): 게시 마감에 유효한 현재 선정이
  - 검산에서 `publishable: true`면 리포트를 발급(이미 있으면 같은 링크)하고 `kind: CANDIDATES`, `reportUrl`, `asOf`, 후보별 `companyId`·`name`·`summary`(Large `shareSummary`)·`keyEvidence`(선정 사유, 다음 가격 근거가 먼저 인용한 그 기업 근거 최대 2개의 `id`·`excerpt`·`periodUnit`)를 만든다. 값은 모두 발급 당시 고정한 리포트 본문에서 가져오므로 채널 글과 링크의 리포트가 같다.
  - 검산에서 `normalZeroCandidates: true`면 `kind: NO_CANDIDATES`, 링크·후보 없음.
  - 그 밖(검산 문제, 게시 기준에 못 미친 PARTIAL, 기록 없음, B03-02 이전 기록)은 요청을 만들지 않는다(보류).
  - 발송, 같은 `selectionId` 중복 방지와 본문이 다른 요청의 `409`, `UNKNOWN`은 B04에서 한다.
- **리포트 발급 시각**: 조회 응답의 `issuedAt`을 KST(`+09:00`)로 낸다.
- **일부 기업이 빠진 주의 게시**(2026-12-20, 팀원 B): 실패·미평가·재검토가 있어도 전체의 90% 이상(`SelectionVerification.MIN_EVALUATED_PERCENT`)을 평가했고 검산 문제 없이 후보가 1~3곳이면 게시한다. 자료 부족·판단 보류·필수조건 미충족은 평가를 마친 것으로 센다. 평가한 기업 수는 채널 글과 리포트에 넣지 않고 관리자 채팅에만 `PUBLISHED_PARTIAL`로 알린다(예: "평가 대상 30곳 중 27곳 평가(실패 2·미평가 0·재검토 1)"). 보류한 `PARTIAL`도 `PUBLICATION_HELD` 설명에 같은 수를 붙인다. 후보가 0곳이면 빠진 기업이 후보였을 수 있으므로 "후보 없음"을 공지하지 않고 보류한다.
- **인계 예시**(architecture `docs/architecture/examples`): `notification-publish-request.json`(FULL), `notification-publish-no-candidates.json`(ZERO), `report-response.json`(웹 비공개 영역, 제안). 세 파일은 architecture의 FULL·ZERO 예시(`large-request-*.json`, `large-job-completed-*.json`, `snapshot-response.json`, `report-issued.json`)를 `src/test/resources/examples/`에 복사해 이 코드로 만든 값이다. `PublicationExamplesTest`가 같은 입력으로 다시 만들어 인계 예시와 같은지 확인하므로, 코드나 예시 한쪽만 바뀌면 테스트가 실패한다.

### 검증 (2026-12-11, 기준 1baae0a + 작업 트리)

- `PublicationExamplesTest` 3건: FULL 예시가 검산을 통과해 `publishable: true`이고 리포트 본문·게시 요청이 인계 예시와 같음(같은 `selectionId`·`reportUrl`), ZERO 예시가 정상 0개이고 링크 없는 공지와 같음, 핵심 근거 순서(다른 기업 인용 제외, 최대 2개)와 다른 선정·후보 없는 본문 거부.
- `ReportTest` 1건 추가(총 8건): 정상 0개의 공지, 검산 문제·B03-02 이전 기록·기록 없음의 보류와 발급 없음.
- `EvaluationBatchStorePostgresTest`: 검산에서 막힌 선정은 보류, 게시 요청의 링크가 발급 링크와 같고 다시 만들어도 같음, 조회 `issuedAt`이 KST.

### B03-04 남은 점

- 알림 서비스의 `POST /v1/publications` 구현과 발송·중복·`409`·`UNKNOWN`은 B04에서 구현했다(아래, `notification-service/README.md`).
- 리포트 화면 필드는 웹 비공개 영역(B05)에서 확정한다. 바뀌면 `ReportBody`와 예시를 함께 고치고 이후 발급분부터 적용된다.

## B04 월요일 09:00 게시 확정과 전달

기준: architecture 결정 기록 30절(PR #26, 2026-12-11 팀원 B 확정), 시스템 구조 §4-1·§4-4, examples §3. 텔레그램 발송과 그 결과는 알림 서비스(`notification-service`)가 맡고, 평가 서비스는 게시 확정과 전달 결과만 남긴다.

- **확정**(`WeeklyPublication`, `PublicationDecision`): 월요일 09:00 KST부터 5분마다(09:00–10:55) 돈다. 배치에 확정 기록이 없으면 정시에 현재였던 선정을 정시 기준으로 판정해 한 번 기록한다.
  - B03-02 검산에서 `publishable: true` → 리포트를 발급하고 `CANDIDATES` 요청(B03-04 `publication`)
  - `normalZeroCandidates: true` → 링크 없는 `NO_CANDIDATES` 요청
  - 그 밖은 `HELD`: `NO_RESULT_BY_CUTOFF`(현재 선정 없음·정시 이후 저장), `NOT_VERIFIED`(검산 전 기록), `NOT_PUBLISHABLE`(미완료·부분 완료·실패·비교 불가·검산 문제, 검산 문제 목록 함께 저장. 리포트를 발급하지 못한 경우도 여기에 넣는다). 게시 요청을 보내지 않고 관리자 알림(`PUBLICATION_HELD`)을 한 번 보낸다.
- **기록(V8 `evaluation_publication`)**: 배치당 한 행(`batch_id` 기본키). 확정 종류·`selectionId`·보류 사유와 문제 목록·보낸 요청 본문·확정 시각은 다시 쓸 수 없다. 전달 결과(`delivered_at` 또는 `delivery_failed_at`)만 한 번 추가한다. `CANDIDATES`는 `publishable` 선정, `NO_CANDIDATES`는 정상 0개 선정에만 DB가 허용한다. 삭제·`TRUNCATE` 불가.
- **전달**(`NotificationClient`): 매 회차 `GET /v1/publications/{selectionId}`로 먼저 확인한다. `404 PUBLICATION_NOT_FOUND`일 때만 같은 본문을 `POST`하고, 응답이 없으면 다시 `GET`으로 확인한다. 알림 서비스가 가지고 있으면(`202`·`200`) 전달 완료. `4xx` 거절은 재시도하지 않고 전달 실패로 기록한다. 10:00까지 넘기지 못하면 전달 실패로 기록하고 관리자 알림(`DELIVERY_FAILED`)을 보낸다. 확정 기록은 그대로 둔다.
- **재시작**: 09:00–10:00 사이에 재시작해도 다음 회차가 기록을 읽어 이어간다. 10:00까지 확정하지 못한 주는 기록하지 않는다(09:00 작업이 돌지 않은 주로 남는다). 그 주 배치 자체가 없으면 기록 없이 관리자에게 한 번 알린다.
- **설정**: `notification.url`(`NOTIFICATION_URL`, 기본 `http://localhost:8083`).

### 검증 (2026-12-13, 기준 ed5f78d + 작업 트리)

- `PublicationDecisionTest` 4건: 게시 가능·정상 0개는 보류 아님, 정시까지 기록 없음·정시 이후 저장, 검산 전 기록, PARTIAL·검산 문제·비교 불가·Large 실패의 사유와 설명.
- `WeeklyPublicationPostgresTest` 13건(격리 PostgreSQL + 루프백 알림 서비스 대역, 텔레그램 없음): 게시 가능 결과의 확정·리포트 링크가 담긴 요청 한 번 전달·다음 회차 재전달 없음·다음 주 지난주 후보, 정상 0개의 링크 없는 공지, PARTIAL·검산 문제의 보류와 게시 요청 0건·관리자 알림 1건(링크 없음)·리포트 미발급, 기록 없음과 정시 이후 저장의 보류, 검산 전 기록 보류, 09:00 전 무동작, 응답 유실 시 GET 확인 후 재전송 없음, 도착하지 않은 요청은 `404` 확인 뒤에만 재전송, 상태 조회 불가 시 전송 없음, 10:00까지 미전달의 실패 기록·관리자 알림 1건·이후 호출 없음, `409` 거절의 재시도 없음, 확정 기록 수정·삭제·중복 삽입 8종 거부.
- 실행: 일회용 PostgreSQL 19(127.0.0.1:55432)로 `:evaluation-service:test :evaluation-service:bootJar --rerun-tasks` 종료 코드 0. 140건 중 135건 통과, 실패 0. 스킵 5건은 따로 띄운 서비스가 필요한 `WeeklyEvaluationLiveTest` 1건과 `PublicationHandOverLiveTest` 4건이다.

### 두 서비스 연결 검증 (`PublicationHandOverLiveTest`)

평가 서비스의 게시 확정이 실제로 실행 중인 알림 서비스를 거쳐 텔레그램 Bot API 대역까지 가는지 본다. 텔레그램 대역은 테스트가 루프백에 띄우고, 알림 서비스는 `TELEGRAM_API_URL`로 그 대역을 바라본다. 실제 텔레그램에는 아무것도 보내지 않는다. `B04_NOTIFICATION_URL`이 없으면 건너뛴다.

위 PostgreSQL 준비에 이어 알림 서비스 jar를 같은 테스트 DB에 붙여 띄운 뒤 실행한다(`fake-token`은 대역용 값이며 실제 토큰을 넣지 않는다).

```powershell
.\gradlew.bat :notification-service:bootJar
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:55432/buffett_b02_test?currentSchema=notification'
$env:SPRING_DATASOURCE_USERNAME = 'b02test'; $env:SPRING_DATASOURCE_PASSWORD = $pw
$env:SERVER_PORT = '18083'; $env:TELEGRAM_API_URL = 'http://127.0.0.1:18999'
$env:TELEGRAM_BOT_TOKEN = 'fake-token'; $env:TELEGRAM_CHANNEL_ID = '@b04-fake-channel'; $env:TELEGRAM_ADMIN_CHAT_ID = 'b04-fake-admin'
Start-Process java -ArgumentList '-jar','notification-service\build\libs\notification-service-0.0.1-SNAPSHOT.jar'

$env:B04_NOTIFICATION_URL = 'http://127.0.0.1:18083'; $env:B04_FAKE_TELEGRAM_PORT = '18999'
.\gradlew.bat :evaluation-service:test --tests 'com.buffetttest.evaluation.publication.PublicationHandOverLiveTest' --rerun-tasks
```

- 결과(2026-12-13, 기준 ed5f78d + 작업 트리): 종료 코드 0, `tests="4" skipped="0" failures="0"`.
  - 후보 게시: 채널 대역에 한 번 도착했다. 본문은 `이번 주 관찰 후보 (2026-12-19 기준)`, `1. 회사명` 다음 줄 요약, 저장된 요청과 같은 `리포트:` 링크, 말미 고지 순이다. 링크 미리보기는 끔, `parse_mode` 없음. 상태 조회는 `POSTED`·`attempts` 1. 다음 회차 실행과 같은 요청 재전송(`202`) 뒤에도 발송은 1건이다.
  - 정상 0개: `이번 주 신규 관찰 후보 없음` 공지, 링크 없음, 말미 고지, `POSTED`.
  - 보류(PARTIAL·검산 문제): 관리자 채팅에만 `PUBLICATION_HELD`(선정 ID·`NOT_PUBLISHABLE`, 링크 없음, 말미 고지)가 갔다. 채널 발송 0건, 알림 서비스 조회 `404`.
  - 텔레그램 응답 유실(대역이 `500`): `UNKNOWN`·`TELEGRAM_RESPONSE_LOST`, 관리자 채팅에 `TELEGRAM_UNKNOWN`(링크 없음). 다음 회차와 같은 요청 재전송 뒤에도 채널 발송은 1건이다.
  - 알림 서비스 로그에 봇 토큰 값이 없음을 확인했다.
- 처음 실행에서 후보 게시가 `400 INVALID_PUBLICATION`으로 거절됐다. 테스트 준비가 선별 기록 없이 계획만 저장해 리포트에 회사명이 빠졌기 때문이다. 운영 경로(`WeeklyScreeningPlanner`)는 선별 기록과 함께 저장하고 이름이 없으면 회사 ID로 채우므로, 테스트 준비를 운영과 같게 고쳤다.

### B04 남은 점

- 실제 텔레그램 채널·관리자 채팅 발송과 홈 서버 연결은 M1에서 확인한다(봇·채널·관리자 채팅 준비와 홈 서버 `.env` 설정은 팀원 A에게 요청 예정).
- `FAILED`·`UNKNOWN`의 재게시 경로와 보류된 주의 관리자 재선정은 B07에서 정한다.

## 관리자 API (backend #50)

텔레그램 관리자 채팅의 명령이 부르는 내부 경로다. Gateway는 라우팅하지 않는다(결정 기록 44절). 오류는 `{"error": 코드}`이고, 어떤 응답에도 리포트 링크와 토큰을 넣지 않는다. `sunday`를 빼면 이번 주 일요일(KST)이고, 일요일이 아니면 `400 INVALID_SUNDAY`다.

| 요청 | 응답 |
| --- | --- |
| `GET /admin/weekly/status?sunday=` | 배치·기업별 Small(현재 시도 상태 `COMPLETED`·`FAILED`·`PENDING`·`NOT_SUBMITTED`, 시도 수, 실패 코드)·선정 시도 목록·게시 결정·채널 게시 상태(알림 서비스 조회, 실패하면 `notificationError: "UNAVAILABLE"`)·리포트 목록. 배치가 없으면 `404 BATCH_NOT_FOUND` (`WeeklyStatus`) |
| `POST /admin/weekly/recover?sunday=` | 게시 결정 전에만. 실패했거나 접수 확인이 없는 기업의 Small을 고정 스냅샷으로 다시 돌리고(아직 도는 작업은 먼저 기다림), 같은 배치에서 새 `selectionId`로 재선정해 기록한다. 이전 시도는 남는다. 바로 `202 {"batchId", "retrying", "waiting"}`, 끝나면 관리자 알림 `RECOVERY_FINISHED`(`selectionId`, `evaluated`/`total`, `selectionStatus` `COMPLETED`·`FAILED`·`NOT_STARTED`·`NOT_RECORDED`, `publishable`). 기다리는 사이 게시 결정이 나면 재선정하지 않고 `NOT_STARTED`와 `reason: "ALREADY_DECIDED"`로 알린다(기다린 Small 결과는 기록). 거절: `404 BATCH_NOT_FOUND`, `409 ALREADY_DECIDED`, `409 RECOVERY_RUNNING`, `409 EVALUATION_RUNNING`, `409 NOTHING_TO_RECOVER` (`WeeklyRecovery`) |
| `POST /admin/weekly/evaluate?sunday=` | 수동 실행(결정 기록 45절). 날짜를 빼면 이번 주 일요일. 지금 선별·점유하고 백그라운드에서 Small·Large를 돌리며 결과는 지금부터 24시간 모은다. 바로 `202 {"batchId", "asOf", "priceDate", "companies"}`, 끝나면 관리자 알림 `EVALUATION_FINISHED`(실패하면 `EVALUATION_FAILED`). 거절: `400 INVALID_SUNDAY`, `409 ALREADY_CLAIMED`(이미 실행한 주), `409 NO_TARGETS`(선별 실패 또는 평가 대상 없음) (`WeeklyAdminController`, #57) |
| `POST /admin/weekly/publish?sunday=` | 부른 시각을 마감으로 게시를 결정하고 알림 서비스에 넘긴다. 결정은 배치당 한 번이다. `200 {"batchId", "decision", "selectionId", "holdReason", "delivered", "deliveryFailed"}`. 거절: `400 INVALID_SUNDAY`, `404 BATCH_NOT_FOUND`, `409 EVALUATION_RUNNING`(그 배치의 평가나 재평가가 도는 중. 봇을 거치지 않고 불러도 끝나기 전 보류로 확정되지 않게) (`WeeklyAdminController`, #57) |
| `POST /admin/reports/{reportId}/revoke` | 본문 `{"reason"}` 필수. `200 {"reportId", "selectionId", "revokedAt"}`. 사유 없음 `400 REASON_REQUIRED`, 없거나 이미 폐기 `404 REPORT_NOT_FOUND` |

- 한 배치에는 첫 평가와 재평가 중 하나만 돈다(`BatchRuns`, 프로세스 메모리). 재시작하면 진행 중인 실행도 없으므로 메모리로 충분하다.
- 기다리는 시간은 `evaluation.recovery-wait`(기본 `PT3H`)로 Small과 Large에 각각 적용한다.

## 주간 평가 관리자 알림 (`EVALUATION_FAILED`·`EVALUATION_FINISHED`)

주간 평가(`WeeklyEvaluationScheduler.dispatch`, 일요일 정기 실행과 `/admin/weekly/evaluate`)가 자체 재시도 뒤에도 끝내지 못한 것(`EVALUATION_FAILED`)과 끝까지 마친 것(`EVALUATION_FINISHED`, #57)을 관리자 채팅에 알린다(`WeeklyRunAlerts`). 실패는 관리자가 게시 결정 전에 `/recover`로 재평가를 부를 수 있게, 완료는 수동 실행 뒤 `/status`를 거듭 부르지 않고 `/publish`로 넘어가게 하기 위함이다.

| 사유 | 때 |
| --- | --- |
| `SMALL` | 스냅샷을 하나도 만들지 못함, 평가를 마친 기업이 없어 Large를 요청하지 않음, 실패 재시도 뒤에도 실패·미평가 기업이 남은 채 선정을 요청함(수를 함께 적음) |
| `LARGE` | 한 번의 자동 재선정 뒤에도 마지막 선정이 `FAILED`, 기록 기한 안에 결과가 오지 않음 |
| 그 단계 | 실행이 예외로 멈춤 |

`EVALUATION_FINISHED`는 마지막 선정이 마감까지 `COMPLETED`로 기록됐을 때 한 번 보낸다(재선정이 통과하면 그 선정). 본문은 `batchId`·`selectionId`·`sunday`·`evaluated`(Small 완료 수)·`total`·`batchResult`·`publishable`(게시 시와 같은 선정 이력의 검산 결과)·`decisionAt`·`manual`·`occurredAt`이다. `manual`은 `/admin/weekly/evaluate`로 시작한 실행이다. Small 일부가 실패한 채 끝나면 `EVALUATION_FAILED`(`SMALL`) 다음에 `EVALUATION_FINISHED`(`publishable=false`)가 간다. 실패·미기록·마감 뒤 기록이면 보내지 않는다.

본문은 `kind`·`batchId`·`selectionId`·`reason`·`detail`·`occurredAt`에 `sunday`와 `decisionAt`(그 실행의 게시 결정 시각)을 더한다. 전송은 백그라운드 스레드 하나에서 요청 순서대로 하므로 실행의 기다림·재시도·기록을 늦추거나 바꾸지 않는다. 관리자 재평가(`WeeklyRecovery`)는 이 알림을 쓰지 않고 `RECOVERY_FINISHED`로 알린다.

- 검증: `WeeklyRunAlertsTest` 12건(실행기·알림 클라이언트 Mockito). 경우마다 1건과 본문 전체, 완료면 `EVALUATION_FINISHED` 1건(정기·수동의 `manual`, 재선정이 통과하면 그 선정, Small 실패 뒤에는 실패 다음), 마감 뒤 기록은 0건, 알림이 백그라운드에만 맡겨지고 실패해도 실행이 기록과 재선정까지 진행함, 재평가 쪽에는 이 알림을 부를 길이 없음.

## 패키지

| 패키지 | 하는 일 |
|---|---|
| `evaluation.batch` | 평가 배치와 주 단위 값(`EvaluationBatch`, `WeeklyEvaluationWindow`, `WeeklyEvaluationPlan`) |
| `evaluation.screening` | 정량 사전 선별. 기업 하나에 대한 판단(공통 제외, 부채비율 급증)은 `ScreeningInput.Company`, 유형별 지표는 `CompanyType`, 순위 매기기는 `WeeklyScreening` |
| `evaluation.run` | 주간 평가 실행·복구 |
| `evaluation.verification` | Small·Large 결과 검증 |
| `evaluation.store` | 배치·선정 저장 |
| `evaluation.publication` | 월요일 게시 결정 |
| `evaluation.report` | 비공개 리포트 |
| `evaluation.admin` | 관리자 API |
| `evaluation.client` | 데이터·AI 워커·알림 서비스 호출. AI 워커 작업 응답은 `ProcessorJob` 레코드로 받는다 |

의존은 `admin`이 맨 위, `batch`가 맨 아래인 한 방향이다(순환 없음). 2026-12-22에 한 패키지에 있던 33개 클래스를 이렇게 나눴다. 동작 변경은 없고, 주의 배치 ID는 `WeeklyEvaluationWindow.batchId()`로 옮겼으며, M1 확인용 `SmokeController`(`/v1/smoke`)는 지웠다. 이동 뒤 `:evaluation-service:test` 218건 통과(실패 0).

## B02 검증 진입점

Backend 루트에서 `.\gradlew.bat :evaluation-service:test :evaluation-service:bootJar`를 사용한다. 루프백 계약 테스트와 배치 조정 테스트는 기본 실행에 포함된다. PostgreSQL 이력 테스트는 별도로 준비한 테스트 전용 `buffett_b02_test`에서만 실행한다. `B02_TEST_JDBC_URL`은 5432보다 큰 포트를 사용하는 `127.0.0.1`의 PostgreSQL URL, `B02_TEST_JDBC_USER`와 `B02_TEST_JDBC_PASSWORD`는 해당 DB에만 접근하는 테스트 자격 증명이다. 실행할 때마다 생성한 스키마에서 Flyway를 적용하고, 테스트를 마치면 그 스키마를 정리한다. 환경 변수가 없으면 이 테스트는 건너뛴다.

### PostgreSQL 이력 테스트 준비

테스트(`EvaluationBatchStorePostgresTest`, `WeeklyPublicationPostgresTest`)는 접속 전에 대상을 검사한다. 호스트는 `127.0.0.1`(`localhost` 불가), 포트는 5432 초과, DB 이름은 `buffett_b02_test`이어야 하며 URL에 쿼리나 사용자 정보를 넣지 않는다. 조건이 어긋나면 접속하지 않고 실패한다. 공유 DB·운영 DB·Compose 기본값(`localhost:5432/buffett`)은 쓰지 않는다. 스키마와 마이그레이션은 테스트가 실행마다 임의 스키마를 만들어 Flyway(V1–V8)로 적용하고 끝나면 지우므로 따로 준비하지 않는다.

Backend 루트의 PowerShell에서 일회용 컨테이너로 실행한다. 비밀번호는 실행할 때마다 만들고 파일이나 기록에 남기지 않는다.

```powershell
$pw = -join ((48..57 + 97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
docker run -d --rm --name b02-pg-test -p 127.0.0.1:55432:5432 `
  -e POSTGRES_DB=buffett_b02_test -e POSTGRES_USER=b02test -e POSTGRES_PASSWORD=$pw postgres:19
docker exec b02-pg-test pg_isready -U b02test -d buffett_b02_test -h 127.0.0.1   # accepting connections 확인

$env:B02_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55432/buffett_b02_test'
$env:B02_TEST_JDBC_USER = 'b02test'
$env:B02_TEST_JDBC_PASSWORD = $pw
.\gradlew.bat :evaluation-service:test :evaluation-service:bootJar --rerun-tasks

docker stop b02-pg-test   # --rm이라 정지와 함께 삭제
Remove-Item Env:B02_TEST_JDBC_URL, Env:B02_TEST_JDBC_USER, Env:B02_TEST_JDBC_PASSWORD
```

- 이미지는 Compose와 같은 `postgres:19`다. 55432가 사용 중이면 5432보다 큰 다른 포트로 바꾸고 URL도 함께 바꾼다.
- `--rerun-tasks`로 이전 결과의 재사용을 막는다.
- 실행 여부는 `build/test-results/test/TEST-com.buffetttest.evaluation.store.EvaluationBatchStorePostgresTest.xml`의 `tests="15" skipped="0" failures="0"`와 `TEST-com.buffetttest.evaluation.publication.WeeklyPublicationPostgresTest.xml`의 `tests="16" skipped="0" failures="0"`로 확인한다. 건너뛰었다면 DB 테스트가 실행되지 않은 것이다.
