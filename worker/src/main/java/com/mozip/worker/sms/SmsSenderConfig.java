package com.mozip.worker.sms;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SmsSenderConfig {

	// sms.provider=solapi가 아니면(로컬, 테스트 기본값) 이 빈이 뜸. SolapiSmsSender가 뜨면 그쪽이 우선
	@Bean
	@ConditionalOnMissingBean(SmsSender.class)
	public SmsSender loggingSmsSender() {
		return new LoggingSmsSender();
	}

}
