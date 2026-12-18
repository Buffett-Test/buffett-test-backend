-- 업종 동향(E19) 원천 응답(연방관보·SEC·국방부 RSS·EIA). fetched_at이 스냅샷 출처의 가용 확인 시각(ARCHIVED_RESPONSE)이다
CREATE TABLE outlook_raw (
    request    TEXT PRIMARY KEY, -- 요청 주소 (인증키 제외)
    body       TEXT NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
