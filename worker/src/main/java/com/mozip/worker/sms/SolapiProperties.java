package com.mozip.worker.sms;

import org.springframework.boot.context.properties.ConfigurationProperties;

// application.yml의 solapi.* 설정
@ConfigurationProperties("solapi")
public record SolapiProperties(
	String apiKey,
	String apiSecret,
	String senderNumber
) {
}
