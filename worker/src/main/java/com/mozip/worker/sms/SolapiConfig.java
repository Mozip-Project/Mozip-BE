package com.mozip.worker.sms;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.solapi.sdk.SolapiClient;
import com.solapi.sdk.message.service.DefaultMessageService;

import lombok.RequiredArgsConstructor;

// sms.provider=solapi일 때만 띄움. 로컬/테스트는 LoggingSmsSender를 쓰므로 SOLAPI API 키가 없어도 기동됨
@Configuration
@RequiredArgsConstructor
@ConditionalOnProperty(name = "sms.provider", havingValue = "solapi")
public class SolapiConfig {

	private final SolapiProperties solapiProperties;

	@Bean
	public DefaultMessageService defaultMessageService() {
		return SolapiClient.INSTANCE.createInstance(solapiProperties.apiKey(), solapiProperties.apiSecret());
	}

}
