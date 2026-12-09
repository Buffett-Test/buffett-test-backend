-- 지수 구성종목 (공식 목록을 받기 전에는 시장별 시가총액 상위 근사).
-- 기간은 [start_date, end_date). 편출 종목은 지우지 않고 end_date만 채운다.
CREATE TABLE constituent (
    market     TEXT NOT NULL CHECK (market IN ('KOSPI', 'KOSDAQ')),
    stock_code TEXT NOT NULL,
    name       TEXT NOT NULL,
    start_date DATE NOT NULL,
    end_date   DATE,
    basis      TEXT NOT NULL, -- 예: MKTCAP_APPROX 20261210
    PRIMARY KEY (market, stock_code, start_date),
    CHECK (end_date IS NULL OR end_date > start_date)
);

-- 종목당 현재 편입 행은 하나
CREATE UNIQUE INDEX constituent_current ON constituent (market, stock_code) WHERE end_date IS NULL;
