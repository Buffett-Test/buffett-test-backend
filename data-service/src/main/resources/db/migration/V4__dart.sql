-- OpenDART 고유번호 (상장사만)
CREATE TABLE dart_corp (
    corp_code   TEXT PRIMARY KEY,
    stock_code  TEXT NOT NULL UNIQUE,
    corp_name   TEXT NOT NULL,
    modify_date TEXT NOT NULL
);

-- 기준일까지 제출된 정기보고서. 같은 기간의 정정본은 접수번호가 더 큰 행
CREATE TABLE dart_report (
    rcept_no  TEXT PRIMARY KEY,
    corp_code TEXT NOT NULL,
    bsns_year INT  NOT NULL,
    month     INT  NOT NULL CHECK (month IN (3, 6, 9, 12)),
    report_nm TEXT NOT NULL,
    rcept_dt  TEXT NOT NULL,
    fs_div    TEXT CHECK (fs_div IN ('CFS', 'OFS')) -- 재무를 받은 보고서만: 연결(CFS)이 없으면 별도(OFS)
);
CREATE INDEX dart_report_period ON dart_report (corp_code, bsns_year, month);

-- 구조화 API 원본 응답 (status 000만). 같은 요청은 다시 부르지 않는다.
-- 정정본이 새로 보이면 그 기간 행을 지워 다시 받는다.
CREATE TABLE dart_raw (
    request    TEXT PRIMARY KEY, -- endpoint?정렬된 인자 (인증키 제외)
    corp_code  TEXT NOT NULL,
    bsns_year  INT,
    reprt_code TEXT,
    body       JSONB NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX dart_raw_period ON dart_raw (corp_code, bsns_year, reprt_code);

-- 정기보고서 원문 (document.xml ZIP). 접수번호가 같으면 내용도 같다
CREATE TABLE dart_document (
    rcept_no   TEXT PRIMARY KEY,
    zip        BYTEA NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
