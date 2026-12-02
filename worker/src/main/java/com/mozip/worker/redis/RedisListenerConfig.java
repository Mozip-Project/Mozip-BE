package com.mozip.worker.redis;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import com.mozip.global.redis.WorkerChannel;

@Configuration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
	name = "worker.legacy-pubsub-enabled", havingValue = "true", matchIfMissing = true)
public class RedisListenerConfig {

	@Bean
	public RedisMessageListenerContainer redisMessageListenerContainer(
		RedisConnectionFactory connectionFactory,
		TaskMessageListener taskMessageListener
	) {
		RedisMessageListenerContainer container = new RedisMessageListenerContainer();
		container.setConnectionFactory(connectionFactory);
		container.addMessageListener(taskMessageListener, new ChannelTopic(WorkerChannel.TASKS));
		return container;
	}

}
