package com.mozip.worker.mail;

// 제공자가 요청을 접수하지 않았다고 명시한 경우에만 자동 재시도를 허용한다.
public class RetryableMailException extends RuntimeException {
	public RetryableMailException(Throwable cause) {
		super("메일 제공자가 요청을 일시 거부했습니다.", cause);
	}
}
