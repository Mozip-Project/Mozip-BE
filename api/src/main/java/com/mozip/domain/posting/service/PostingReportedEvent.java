package com.mozip.domain.posting.service;

import java.time.LocalDateTime;

import com.mozip.domain.posting.entity.ReportReason;

// 커밋 후에도 추가 조회 없이 알림을 만들 수 있도록 신고 접수 시점의 값만 담음
public record PostingReportedEvent(
	Long reportId,
	Long postingId,
	String postingTitle,
	Long organizationId,
	String organizationName,
	Long reporterUserId,
	ReportReason reason,
	String detail,
	LocalDateTime reportedAt
) {
}
