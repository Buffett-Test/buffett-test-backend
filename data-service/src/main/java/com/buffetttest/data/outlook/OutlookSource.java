package com.buffetttest.data.outlook;

import java.util.List;

/** 업종 동향 출처 하나. 무엇을 요청하고 응답을 어떻게 항목으로 만드는지 안다. 받아 오는 일은 {@link OutlookArchive}가 한다 */
interface OutlookSource {

	/** 이 섹터·기간에 볼 것. 키가 없거나 섹터에 해당 자료가 없으면 빈 목록 */
	List<OutlookQuery> queries(Sector sector, Window w);
}
