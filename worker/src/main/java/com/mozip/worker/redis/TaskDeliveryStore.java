package com.mozip.worker.redis;

import java.util.List;

import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.mozip.global.redis.MailTaskStream;

import lombok.RequiredArgsConstructor;

// 외부 발송과 Redis는 하나의 트랜잭션이 될 수 없으므로 오래된 SENDING은 자동 재발송하지 않는다.
@Component
@RequiredArgsConstructor
class TaskDeliveryStore {
	private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>("""
		local state = redis.call('GET', KEYS[1])
		if state == 'SENT' or state == 'DEAD' then return 2 end
		local now = tonumber(redis.call('TIME')[1])
		if state then
		  if now - tonumber(state) < 120 then return 0 end
		  return -1
		end
		redis.call('SET', KEYS[1], tostring(now))
		return 1
		""", Long.class);
	private static final DefaultRedisScript<Long> COMPLETE = new DefaultRedisScript<>("""
		if redis.call('GET', KEYS[1]) ~= 'DEAD' then
		  redis.call('SET', KEYS[1], 'SENT', 'EX', 604800)
		end
		redis.call('XACK', KEYS[2], ARGV[1], ARGV[2])
		return redis.call('XDEL', KEYS[2], ARGV[2])
		""", Long.class);
	private static final DefaultRedisScript<Long> DEAD = new DefaultRedisScript<>("""
		local state = redis.call('GET', KEYS[1])
		if state ~= 'SENT' and state ~= 'DEAD' then
		  local rows = redis.call('XRANGE', KEYS[2], ARGV[2], ARGV[2])
		  if #rows > 0 then
		    local fields = rows[1][2]
		    table.insert(fields, 'sourceId'); table.insert(fields, ARGV[2])
		    table.insert(fields, 'failureReason'); table.insert(fields, ARGV[3])
		    redis.call('XADD', KEYS[3], '*', unpack(fields))
		  end
		  redis.call('SET', KEYS[1], 'DEAD', 'EX', 604800)
		end
		redis.call('XACK', KEYS[2], ARGV[1], ARGV[2])
		return redis.call('XDEL', KEYS[2], ARGV[2])
		""", Long.class);

	private final StringRedisTemplate redisTemplate;
	private final MessageDeliveryHandler messageDeliveries;

	long acquire(MapRecord<String, String, String> record) {
		Long result = redisTemplate.execute(ACQUIRE, List.of(key(record)));
		if (result == null) throw new IllegalStateException("전달 상태 조회 실패");
		return result;
	}

	void complete(MapRecord<String, String, String> record) {
		redisTemplate.execute(COMPLETE, List.of(key(record), MailTaskStream.KEY),
			MailTaskStream.CONSUMER_GROUP, record.getId().getValue());
	}

	void retryRejected(MapRecord<String, String, String> record) {
		redisTemplate.delete(key(record));
	}

	void deadLetter(MapRecord<String, String, String> record, String reason) {
		// DB 반영 실패 시 ACK하지 않아 pending 회수에서 다시 반영할 수 있게 한다.
		messageDeliveries.failed(record.getValue(), reason);
		redisTemplate.execute(DEAD, List.of(key(record), MailTaskStream.KEY, MailTaskStream.DLQ_KEY),
			MailTaskStream.CONSUMER_GROUP, record.getId().getValue(), reason);
	}

	String key(MapRecord<String, String, String> record) {
		return MailTaskStream.KEY + ":delivery:" + record.getValue().getOrDefault("deliveryId", record.getId().getValue());
	}
}
