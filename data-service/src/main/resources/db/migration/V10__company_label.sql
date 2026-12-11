-- A06 종목 라벨(결정 기록 25절). 기준일마다 한 행. 사람이 검수해 APPROVED로 바꾼 것만 사전 선별에 쓴다
CREATE TABLE company_label (
    corp_code      TEXT        NOT NULL,
    as_of          DATE        NOT NULL,
    industry_code  TEXT,                 -- 주 업종(DART 업종코드, 라벨링 시점)
    labels         JSONB       NOT NULL, -- [{label, share, segments}] 최대 3개
    evidence       JSONB       NOT NULL, -- 워커가 준 부문별 라벨·매출·원문 인용과 원문 확인 여부(근거)
    company_type   TEXT,
    rationale      TEXT,
    issues         JSONB       NOT NULL,
    source_ids     JSONB       NOT NULL, -- 근거로 보낸 정기보고서 rcept_no
    model          TEXT,
    prompt_version TEXT,
    status         TEXT        NOT NULL DEFAULT 'PENDING_REVIEW', -- PENDING_REVIEW | APPROVED
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at    TIMESTAMPTZ,
    PRIMARY KEY (corp_code, as_of)
);
