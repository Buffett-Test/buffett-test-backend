-- 스냅샷 스키마 4절: 배치 공통 종가의 거래일. 버전 1 고정 스냅샷(V2)은 값이 없어 그대로 둔다
ALTER TABLE snapshot ADD COLUMN price_date DATE;
ALTER TABLE snapshot ADD CONSTRAINT snapshot_price_date_required CHECK (schema_version = 1 OR price_date IS NOT NULL);
