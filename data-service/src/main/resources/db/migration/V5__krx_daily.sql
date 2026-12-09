-- KRX 일별매매정보 원본 중 쓰는 열. 공개 영역에 내보내지 않는다 (재배포 조건 미확인)
CREATE TABLE krx_daily (
    bas_dd    TEXT   NOT NULL, -- YYYYMMDD
    isu_cd    TEXT   NOT NULL,
    market    TEXT   NOT NULL,
    isu_nm    TEXT   NOT NULL,
    sect      TEXT   NOT NULL,
    close     BIGINT,
    change    BIGINT,
    volume    BIGINT,
    mktcap    BIGINT,
    list_shrs BIGINT,
    PRIMARY KEY (bas_dd, isu_cd)
);
