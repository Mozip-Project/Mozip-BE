package com.mozip.domain.application.dto;

// tab 인자와 상관없이 세 탭 개수 모두. myApplications 응답에 포함
public record MyApplicationTabCounts(int writing, int inProgress, int ended) {
}
