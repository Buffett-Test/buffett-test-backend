-- 공개 영역 기업 목록의 정렬용 재무 비율 (웹 화면 설계 3-3). 주간 수집 뒤 최근 사업연도 값으로 덮어쓴다. DART 재무만 쓴다
CREATE TABLE public_ratio (
    stock_code       TEXT PRIMARY KEY,
    period           TEXT NOT NULL, -- 예: FY2025
    roe              NUMERIC,
    operating_margin NUMERIC,
    debt_ratio       NUMERIC,
    computed_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
