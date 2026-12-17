package com.booth.search.mq;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CanalTopology {

    public static final String EXCHANGE = "booth.canal";
    public static final String QUEUE = "booth.search.canal";
    public static final String ROUTING_KEY = "booth.product";
    public static final String DLX = "booth.canal.dlx";
    public static final String DLQ = "booth.search.canal.dlq";
    public static final String DLQ_ROUTING_KEY = "booth.product.dlq";

    @Bean
    public TopicExchange canalExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange canalDlx() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    public Queue canalQueue() {
        return QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue canalDlq() {
        return QueueBuilder.durable(DLQ).build();
    }

    @Bean
    public Binding canalBinding(Queue canalQueue, TopicExchange canalExchange) {
        return BindingBuilder.bind(canalQueue).to(canalExchange).with(ROUTING_KEY);
    }

    @Bean
    public Binding canalDlqBinding(Queue canalDlq, DirectExchange canalDlx) {
        return BindingBuilder.bind(canalDlq).to(canalDlx).with(DLQ_ROUTING_KEY);
    }
}
