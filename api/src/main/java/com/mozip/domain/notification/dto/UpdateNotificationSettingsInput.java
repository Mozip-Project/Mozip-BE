package com.mozip.domain.notification.dto;

public record UpdateNotificationSettingsInput(
	boolean notifyResult,
	boolean notifyScrap,
	boolean notifyOperator,
	// null이면 바꾸지 않음
	Boolean marketingAgreed
) {
}
