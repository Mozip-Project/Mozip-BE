package com.mozip.global.redis;

// 일반 메일과 인증 메일/문자의 내구성 큐. 소비 그룹은 하나이며 성공한 원본은 ACK/XDEL한다 (결정 012).
public final class MailTaskStream {

	public static final String KEY = "mozip:worker:mail-tasks";
	public static final String DLQ_KEY = "mozip:worker:mail-tasks:dlq";
	public static final String CONSUMER_GROUP = "worker";

	private MailTaskStream() {
	}

}
