package com.mozip.worker.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.mozip.global.redis.MailTaskStream;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

@Component
public class WorkerQueueMetrics {
	private static final org.springframework.data.redis.core.script.DefaultRedisScript<java.util.List> QUEUE =
		new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
			local pending, lag = -1, -1
			for _, group in ipairs(redis.call('XINFO', 'GROUPS', KEYS[1])) do
			  local values = {}
			  for i = 1, #group, 2 do values[group[i]] = group[i+1] end
			  if values['name'] == ARGV[1] then
			    pending = values['pending']
			    lag = values['lag'] or -1
			  end
			end
			return {pending, lag, redis.call('XLEN', KEYS[2])}
			""", java.util.List.class);
	private final StringRedisTemplate redisTemplate;
	private volatile double backlog = Double.NaN;
	private volatile double pending = Double.NaN;
	private volatile double deadLetters = Double.NaN;

	public WorkerQueueMetrics(StringRedisTemplate redisTemplate, MeterRegistry meters) {
		this.redisTemplate = redisTemplate;
		Gauge.builder("worker.tasks.backlog", this, value -> value.backlog).register(meters);
		Gauge.builder("worker.tasks.pending", this, value -> value.pending).register(meters);
		Gauge.builder("worker.tasks.dead.letters", this, value -> value.deadLetters).register(meters);
	}

	@Scheduled(fixedDelay = 15000)
	public void collect() {
		try {
			var values = redisTemplate.execute(QUEUE, java.util.List.of(MailTaskStream.KEY, MailTaskStream.DLQ_KEY),
				MailTaskStream.CONSUMER_GROUP);
			pending = ((Number)values.get(0)).doubleValue();
			double lag = ((Number)values.get(1)).doubleValue();
			backlog = lag < 0 ? Double.NaN : pending + lag;
			deadLetters = ((Number)values.get(2)).doubleValue();
		} catch (RuntimeException e) {
			backlog = pending = deadLetters = Double.NaN;
		}
	}
}
