package com.mozip.global.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// application.yml의 aws.s3.* 설정
@ConfigurationProperties("aws.s3")
public record S3Properties(
	String bucket,
	String region,
	@DefaultValue("PT10M") Duration presignedUrlExpiration,
	@DefaultValue("PT10M") Duration presignedGetExpiration,
	// 공개 이미지(ORG_LOGO/POSTING_IMAGE/PROFILE_IMAGE)용 presigned GET. 서명 자체의 유효 기간
	@DefaultValue("PT24H") Duration publicGetExpiration,
	// Redis에 URL을 캐싱하는 기간과 S3 응답 Cache-Control max-age. publicGetExpiration보다 짧아야
	// 캐시가 만료된 뒤에도 서명이 아직 유효해서 새 URL을 다시 받을 수 있음
	@DefaultValue("PT23H") Duration publicGetCacheTtl
) {
}
