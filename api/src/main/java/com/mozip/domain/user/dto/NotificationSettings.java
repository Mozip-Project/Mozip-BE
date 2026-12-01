package com.mozip.domain.user.dto;

import java.time.LocalDateTime;

import com.mozip.domain.user.entity.User;

public record NotificationSettings(
	boolean notifyResult,
	boolean notifyScrap,
	boolean notifyOperator,
	boolean marketingAgreed,
	LocalDateTime marketingAgreedAt
) {

	public static NotificationSettings from(User user) {
		return new NotificationSettings(user.isNotifyResult(), user.isNotifyScrap(), user.isNotifyOperator(),
			user.isMarketingAgreed(), user.getMarketingAgreedAt());
	}

}
