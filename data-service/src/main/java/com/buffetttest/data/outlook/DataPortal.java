package com.buffetttest.data.outlook;

/** 공공데이터포털(apis.data.go.kr) 호출. 요청 기록에는 키 자리에 DATA_GO_KR_KEY를 남긴다 */
record DataPortal(String key) {

	boolean available() {
		return !key.isBlank();
	}

	OutlookCall call(String path, String params) {
		String base = "https://apis.data.go.kr" + path + "?serviceKey=";
		return OutlookCall.of(base + "DATA_GO_KR_KEY" + params).url(OutlookCall.withoutAsOf(base + OutlookCall.enc(key) + params))
				.check(DataPortal::rejectError);
	}

	/** 오류(키·조회 기간 등)도 200으로 온다 */
	private static void rejectError(String body) {
		if (!body.matches("(?s).*<resultCode>0+</resultCode>.*")) {
			throw new IllegalStateException("공공데이터포털 " + body.replaceAll("(?s).*<resultMsg>([^<]*)</resultMsg>.*", "$1"));
		}
	}
}
