package com.mozip.worker.sms;

import lombok.extern.slf4j.Slf4j;

// sms.provider=solapi가 아닌 환경(로컬, 테스트)의 기본 구현. 실제 발송 없이 로그만 남김
// @Component에 @ConditionalOnMissingBean(SmsSender.class)를 걸면 자기 자신이 이미 등록된 SmsSender로 잡혀
// 조건이 항상 거짓이 되므로(자기참조), 빈 등록은 SmsSenderConfig의 @Bean 메서드로 옮김
@Slf4j
class LoggingSmsSender implements SmsSender {

	@Override
	public void send(String to, String text) {
		log.info("[LoggingSmsSender] to={}, text={}", to, text);
	}

}
