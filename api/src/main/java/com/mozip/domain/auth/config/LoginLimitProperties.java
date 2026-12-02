package com.mozip.domain.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;

@Validated
@ConfigurationProperties("auth.login-limit")
public record LoginLimitProperties(
	@DefaultValue("60") @Min(1) int ipAttempts,
	@DefaultValue("10") @Min(1) int accountAttempts,
	@DefaultValue("300") @Min(1) int windowSeconds,
	@DefaultValue java.util.List<String> trustedProxies
) {
}
