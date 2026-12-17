package com.booth.search.mq;

import com.booth.search.service.CanalSyncService;
import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Slf4j
@Component
public class CanalProductListener {

    private final CanalSyncService canalSyncService;
    private final Counter dlqCounter;
    private final RetryTemplate retryTemplate;

    @Autowired
    public CanalProductListener(CanalSyncService canalSyncService, MeterRegistry meterRegistry) {
        this(canalSyncService, meterRegistry,
                RetryTemplate.builder()
                        .maxAttempts(3)
                        .exponentialBackoff(200, 3.0, 2000)
                        .notRetryOn(IllegalArgumentException.class)
                        .build());
    }

    CanalProductListener(CanalSyncService canalSyncService, MeterRegistry meterRegistry, RetryTemplate retryTemplate) {
        this.canalSyncService = canalSyncService;
        this.dlqCounter = Counter.builder("booth.search.canal.dlq")
                .description("Canal 商品变更消息进入死信队列次数")
                .register(meterRegistry);
        this.retryTemplate = retryTemplate;
    }

    @RabbitListener(queues = CanalTopology.QUEUE)
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        try {
            retryTemplate.execute(context -> {
                canalSyncService.accept(body);
                return null;
            });
            channel.basicAck(tag, false);
        } catch (IllegalArgumentException e) {
            log.error("商品变更消息格式非法，进入死信", e);
            dlqCounter.increment();
            channel.basicNack(tag, false, false);
        } catch (RuntimeException e) {
            log.error("处理商品变更失败，进入死信", e);
            dlqCounter.increment();
            channel.basicNack(tag, false, false);
        }
    }
}
