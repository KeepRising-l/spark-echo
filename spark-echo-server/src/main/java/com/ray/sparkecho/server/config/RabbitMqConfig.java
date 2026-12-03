package com.ray.sparkecho.server.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 后台异步复盘 RabbitMQ 拓扑：
 * review.exchange -> review.queue（手动 ACK）
 * 重试耗尽 basicNack(requeue=false) -> review.dlx -> review.dlq（死信落库 FAILED）
 */
@Configuration
public class RabbitMqConfig {

    public static final String REVIEW_EXCHANGE = "review.exchange";
    public static final String REVIEW_QUEUE = "review.queue";
    public static final String REVIEW_ROUTING_KEY = "review.task";

    public static final String REVIEW_DLX = "review.dlx";
    public static final String REVIEW_DLQ = "review.dlq";
    public static final String REVIEW_DLQ_ROUTING_KEY = "review.dlq";

    @Bean
    public DirectExchange reviewExchange() {
        return new DirectExchange(REVIEW_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange reviewDlx() {
        return new DirectExchange(REVIEW_DLX, true, false);
    }

    @Bean
    public Queue reviewQueue() {
        return QueueBuilder.durable(REVIEW_QUEUE)
                .withArgument("x-dead-letter-exchange", REVIEW_DLX)
                .withArgument("x-dead-letter-routing-key", REVIEW_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue reviewDlq() {
        return QueueBuilder.durable(REVIEW_DLQ).build();
    }

    @Bean
    public Binding reviewQueueBinding() {
        return BindingBuilder.bind(reviewQueue()).to(reviewExchange()).with(REVIEW_ROUTING_KEY);
    }

    @Bean
    public Binding reviewDlqBinding() {
        return BindingBuilder.bind(reviewDlq()).to(reviewDlx()).with(REVIEW_DLQ_ROUTING_KEY);
    }

    @Bean
    public MessageConverter rabbitMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
