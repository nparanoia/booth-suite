package com.booth.agent.config;

import com.booth.agent.chat.RunRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executor;

@Configuration
public class AppConfig {

    @Bean
    RestClient.Builder restClientBuilder() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(15));
        return RestClient.builder().requestFactory(factory);
    }

    @Bean(name = "chatStreamExecutor")
    Executor chatStreamExecutor(
            @Value("${booth.agent.stream.core-pool-size:8}") int corePoolSize,
            @Value("${booth.agent.stream.max-pool-size:32}") int maxPoolSize,
            @Value("${booth.agent.stream.queue-capacity:200}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("booth-agent-stream-");
        executor.initialize();
        return executor;
    }

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    @ConditionalOnProperty(name = "booth.agent.stream.pubsub-cancel-enabled", havingValue = "true", matchIfMissing = true)
    RedisMessageListenerContainer runCancelListenerContainer(RedisConnectionFactory connectionFactory,
                                                             RunRegistry runRegistry) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (message, pattern) -> runRegistry.onRemoteCancel(new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(RunRegistry.CANCEL_CHANNEL));
        return container;
    }
}
