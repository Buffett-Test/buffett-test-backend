-- KRX 일별매매정보를 받은 기록. 휴장일(행 0개)도 남겨 다시 부르지 않는다
CREATE TABLE krx_fetch (
    bas_dd     TEXT NOT NULL,
    market     TEXT NOT NULL,
    rows       INT  NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (bas_dd, market)
);
INSERT INTO krx_fetch (bas_dd, market, rows) SELECT bas_dd, market, count(*) FROM krx_daily GROUP BY 1, 2;

-- ECOS 응답 원본. fetched_at이 스냅샷 출처의 가용 확인 시각(ARCHIVED_RESPONSE)이다
CREATE TABLE ecos_raw (
    request    TEXT PRIMARY KEY, -- 통계코드/주기/시작/끝/항목 (인증키 제외)
    body       JSONB NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
