package com.mozip.domain.evaluation.dto;

import java.util.List;

public record PostingApplicationPage(
	List<PostingApplicationRow> rows,
	// "전체 N" 탭 숫자. 검색어만 적용하고 포지션 탭은 무시
	int totalCount,
	// 검색어만 적용
	List<PositionCount> positionCounts,
	int page,
	// 포지션 탭과 검색어를 모두 적용한 건수로 계산
	int totalPages
) {
}
