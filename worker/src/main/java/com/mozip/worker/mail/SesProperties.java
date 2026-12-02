package com.mozip.worker.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// application.yml의 aws.ses.* 설정
@ConfigurationProperties("aws.ses")
public record SesProperties(
	@DefaultValue("ap-northeast-2") String region,
	String senderAddress,
	String senderName,
	// SES 계정의 초당 발송 한도. 공고 하나에 지원자 수백 명이 몰려도 이 속도를 넘지 않게 SesMailSender가 조절함
	@DefaultValue("10") int maxSendsPerSecond
) {
}
