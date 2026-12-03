package com.mozip.worker.image;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@ConditionalOnProperty(name = "images.webp.enabled", havingValue = "true")
public class ImageSchedulingConfig {

	// 이미지 스케줄러 등록으로 Boot 기본 빈이 사라져도 기존 예약 작업은 별도 스레드를 유지한다
	@Bean
	@ConditionalOnMissingBean(name = "taskScheduler")
	public ThreadPoolTaskScheduler taskScheduler() {
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.setPoolSize(1);
		scheduler.setThreadNamePrefix("scheduling-");
		return scheduler;
	}

	// 이미지 변환이 공고 마감 스케줄러와 메일 발송을 지연시키지 않게 별도 스레드 사용
	@Bean
	public ThreadPoolTaskScheduler imageTaskScheduler() {
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.setPoolSize(1);
		scheduler.setThreadNamePrefix("image-conversion-");
		return scheduler;
	}
}
