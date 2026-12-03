package com.ray.sparkecho.server.review;

import com.rabbitmq.client.Channel;
import com.ray.sparkecho.server.config.RabbitMqConfig;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.review.dto.ReviewMessage;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import com.ray.sparkecho.server.review.mapper.ReviewTaskMapper;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReviewMqConsumerTest {

    @Test
    void consumerAcksOnSuccess() throws Exception {
        ReviewService reviewService = mock(ReviewService.class);
        ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        Channel channel = mock(Channel.class);

        ReviewMqConsumer consumer = new ReviewMqConsumer(reviewService, taskMapper, rabbitTemplate, new SparkEchoProperties());
        ReviewMessage payload = new ReviewMessage(10L, 1L, LocalDate.now(), ReviewTask.TRIGGER_MANUAL);

        consumer.onMessage(payload, rawMessage(7L), channel);

        verify(reviewService).executeReviewTask(payload);
        verify(channel).basicAck(7L, false);
    }

    @Test
    void consumerRetriesBeforeLimitAndRoutesToDlqWhenExhausted() throws Exception {
        ReviewService reviewService = mock(ReviewService.class);
        ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        Channel channel = mock(Channel.class);
        SparkEchoProperties props = new SparkEchoProperties();
        props.getReview().setMaxRetries(2);

        ReviewMessage payload = new ReviewMessage(11L, 1L, LocalDate.now(), ReviewTask.TRIGGER_MANUAL);
        doThrow(new RuntimeException("LLM timeout")).when(reviewService).executeReviewTask(payload);

        // 第 1 次失败（retryCount=0 -> 1 < 2）：重新入队 + basicAck 旧消息
        ReviewTask firstAttempt = new ReviewTask();
        firstAttempt.setId(11L);
        firstAttempt.setRetryCount(0);
        when(taskMapper.findById(11L)).thenReturn(firstAttempt);

        ReviewMqConsumer consumer = new ReviewMqConsumer(reviewService, taskMapper, rabbitTemplate, props);
        consumer.onMessage(payload, rawMessage(8L), channel);

        verify(taskMapper).updateStatus(11L, ReviewTask.STATUS_PENDING, 1, "LLM timeout");
        verify(rabbitTemplate).convertAndSend(RabbitMqConfig.REVIEW_EXCHANGE, RabbitMqConfig.REVIEW_ROUTING_KEY, payload);
        verify(channel).basicAck(8L, false);

        // 第 2 次失败（retryCount=1 -> 2 >= 2）：basicNack(requeue=false) 路由至死信队列
        ReviewTask secondAttempt = new ReviewTask();
        secondAttempt.setId(11L);
        secondAttempt.setRetryCount(1);
        when(taskMapper.findById(11L)).thenReturn(secondAttempt);

        consumer.onMessage(payload, rawMessage(9L), channel);
        verify(channel).basicNack(9L, false, false);

        // 死信消费者接手并置 FAILED
        ReviewTask dlqTask = new ReviewTask();
        dlqTask.setId(11L);
        dlqTask.setRetryCount(2);
        dlqTask.setErrorMsg("LLM timeout");
        when(taskMapper.findById(11L)).thenReturn(dlqTask);

        ReviewDlqConsumer dlqConsumer = new ReviewDlqConsumer(taskMapper);
        dlqConsumer.onDeadLetter(payload, rawMessage(10L), channel);

        verify(taskMapper).updateStatus(eq(11L), eq(ReviewTask.STATUS_FAILED), eq(2), anyString());
        verify(channel).basicAck(10L, false);
    }

    private static Message rawMessage(long deliveryTag) {
        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(deliveryTag);
        return new Message(new byte[0], props);
    }
}
