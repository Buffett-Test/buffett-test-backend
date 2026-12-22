package com.buffetttest.data.outlook;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 출처에 보낼 요청 하나와, 응답 본문을 항목으로 만드는 법 */
record OutlookQuery(String kind, OutlookCall call, Function<String, List<Map<String, Object>>> parse) {}
