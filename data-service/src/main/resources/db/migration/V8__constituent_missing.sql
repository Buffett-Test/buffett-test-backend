-- 현재 구성종목이 KRX 일별 시세에서 사라진 첫 priceDate (상장폐지 의심, 결정 기록 19절). 기록만 하고 편출은 6·12월 수동 갱신
ALTER TABLE constituent ADD COLUMN missing_since DATE;
