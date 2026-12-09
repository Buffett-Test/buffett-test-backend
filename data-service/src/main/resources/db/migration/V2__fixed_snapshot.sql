-- M1용 고정 스냅샷 1개 (값은 가짜). 실제 수집 스냅샷(A03)이 생기면 지운다.
INSERT INTO snapshot (snapshot_id, company_id, as_of, schema_version, body)
VALUES (
    'SN-fixture-005930',
    '005930',
    '2026-12-17T18:00:00+09:00',
    1,
    $json$
    {
      "schemaVersion": 1,
      "snapshotId": "SN-fixture-005930",
      "companyId": "005930",
      "asOf": "2026-12-17T18:00:00+09:00",
      "createdAt": "2026-12-17T18:05:00+09:00",
      "basis": {"consolidation": "CONSOLIDATED", "currency": "KRW", "amountUnit": "WON"},
      "sources": [
        {"sourceId": "S1", "kind": "DART_REPORT", "reportType": "Q3", "rceptNo": "20261114000123",
         "periodEnd": "2026-09-30", "publishedAt": "2026-11-14"},
        {"sourceId": "S2", "kind": "KRX_PRICE", "publishedAt": "2026-12-17"}
      ],
      "sections": {
        "coreFinancials": {
          "evidenceId": "E01", "sourceIds": ["S1"], "presence": "PRESENT",
          "rows": [{"period": "2026Q3", "periodType": "CUMULATIVE", "revenue": 200000000000000,
                    "operatingIncome": 30000000000000, "netIncome": 25000000000000,
                    "netIncomeControlling": 24000000000000, "totalAssets": 500000000000000,
                    "totalLiabilities": 100000000000000, "totalEquity": 400000000000000,
                    "equityControlling": 390000000000000, "cfo": 50000000000000, "cfi": -30000000000000,
                    "cff": -5000000000000, "capex": 25000000000000, "cash": 90000000000000, "borrowings": 10000000000000}]
        },
        "businessOverview": {
          "evidenceId": "E04", "sourceIds": ["S1"], "presence": "PRESENT",
          "summary": "고정 스냅샷의 가짜 사업 요약."
        },
        "valuation": {
          "evidenceId": "E16", "sourceIds": ["S2"], "presence": "PRESENT",
          "close": 70000, "marketCap": 420000000000000, "per": 14.0, "pbr": 1.1, "roe": 0.08
        }
      }
    }
    $json$::jsonb
);
