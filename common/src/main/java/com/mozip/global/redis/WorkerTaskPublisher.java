package com.mozip.global.redis;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class WorkerTaskPublisher {
	private final StringRedisTemplate redisTemplate;

	public void publish(WorkerTaskType type, Map<String, String> payload) {
		Map<String, String> fields = new LinkedHashMap<>(payload);
		fields.put("type", type.name());
		// 결과 메일은 기존 DB 전달 ID를 유지해 재적재해도 같은 작업으로 식별한다.
		fields.putIfAbsent("deliveryId", UUID.randomUUID().toString());
		fields.put("createdAt", Instant.now().toString());
		redisTemplate.opsForStream().add(StreamRecords.newRecord().ofMap(fields).withStreamKey(MailTaskStream.KEY));
	}
}
