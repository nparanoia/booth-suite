package com.booth.trade.mq;

import com.booth.common.core.exception.BizException;
import com.booth.trade.service.SeckillPlaceService;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.TradeMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Slf4j
@Component
public class SeckillOrderListener {

    private final ObjectMapper objectMapper;
    private final SeckillPlaceService seckillPlaceService;
    private final TradeMetrics tradeMetrics;
    private final RetryTemplate retryTemplate;

    @Autowired
    public SeckillOrderListener(ObjectMapper objectMapper, SeckillPlaceService seckillPlaceService,
                                TradeMetrics tradeMetrics) {
        this(objectMapper, seckillPlaceService, tradeMetrics,
                RetryTemplate.builder()
                        .maxAttempts(3)
                        .exponentialBackoff(200, 3.0, 2000)
                        .notRetryOn(BizException.class)
                        .build());
    }

    SeckillOrderListener(ObjectMapper objectMapper, SeckillPlaceService seckillPlaceService,
                         TradeMetrics tradeMetrics, RetryTemplate retryTemplate) {
        this.objectMapper = objectMapper;
        this.seckillPlaceService = seckillPlaceService;
        this.tradeMetrics = tradeMetrics;
        this.retryTemplate = retryTemplate;
    }

    @RabbitListener(queues = SeckillMq.QUEUE)
    public void onOrder(Message message, Channel channel, @Header(AmqpHeaders.DELIVERY_TAG) long tag) throws IOException {
        SeckillOrderMessage body = null;
        try {
            body = objectMapper.readValue(
                    new String(message.getBody(), StandardCharsets.UTF_8), SeckillOrderMessage.class);
            SeckillOrderMessage payload = body;
            retryTemplate.execute(context -> {
                seckillPlaceService.handle(payload);
                return null;
            });
            channel.basicAck(tag, false);
        } catch (Exception e) {
            log.error("秒杀下单消息失败，进入死信", e);
            if (body != null) {
                try {
                    seckillPlaceService.compensateDeadLetter(body, "系统繁忙，下单未完成，请重试");
                } catch (RuntimeException compEx) {
                    log.error("秒杀死信补偿异常，requestId={}，orderSn={}", body.requestId(), body.orderSn(), compEx);
                }
            }
            tradeMetrics.mqDeadLettered(SeckillMq.QUEUE);
            channel.basicNack(tag, false, false);
        }
    }
}
