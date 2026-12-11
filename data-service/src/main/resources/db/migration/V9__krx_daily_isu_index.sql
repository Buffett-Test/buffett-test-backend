-- 종목별 조회(상장사 목록의 종목별 최근 시세, 시세 이력)용. 기본키는 (bas_dd, isu_cd)라 종목 기준 조회에 쓰이지 않았다
CREATE INDEX krx_daily_isu_bas_dd ON krx_daily (isu_cd, bas_dd);
