package com.mozip.global.security.graphql;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;

@Validated
@ConfigurationProperties("graphql.limits")
public record GraphqlLimitProperties(
	@DefaultValue("12") @Min(1) int depth,
	@DefaultValue("20000") @Min(1) int complexity,
	@DefaultValue("30") @Min(1) int aliases,
	@DefaultValue("1000") @Min(1) int fields,
	@DefaultValue("65536") @Min(1) int documentCharacters
) {
}
