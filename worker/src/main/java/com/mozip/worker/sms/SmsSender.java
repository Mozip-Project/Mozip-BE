package com.mozip.worker.sms;

// 문자 발송 공통 인터페이스. 휴대폰 인증번호 문자(phone)가 씀
public interface SmsSender {

	void send(String to, String text);

}
