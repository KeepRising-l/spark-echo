package com.ray.sparkecho.server.review;

import com.rabbitmq.client.Channel;
import com.ray.sparkecho.server.config.RabbitMqConfig;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.review.dto.ReviewMessage;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import com.ray.sparkecho.server.review.mapper.ReviewTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 后台复盘主队列消费者（手动 ACK + 有限次重试 + 耗尽转 review.dlq 死信队列）。
 */
@Component
public class ReviewMqConsumer {

    private static final Logger log = LoggerFactory.getLogger(ReviewMqConsumer.class);

    private final ReviewService reviewService;
    private final ReviewTaskMapper taskMapper;
    private final RabbitTemplate rabbitTemplate;
    private final SparkEchoProperties properties;

    public ReviewMqConsumer(
            ReviewService reviewService,
            ReviewTaskMapper taskMapper,
            RabbitTemplate rabbitTemplate,
            SparkEchoProperties properties
    ) {
        this.reviewService = reviewService;
        this.taskMapper = taskMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
    }

    @RabbitListener(queues = RabbitMqConfig.REVIEW_QUEUE)
    public void onMessage(ReviewMessage payload, Message rawMessage, Channel channel) throws IOException {
        long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
        try {
            reviewService.executeReviewTask(payload);
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            handleFailure(payload, deliveryTag, channel, ex);
        }
    }

    private void handleFailure(ReviewMessage payload, long deliveryTag, Channel channel, Exception ex) throws IOException {
        int maxRetries = Math.max(1, properties.getReview().getMaxRetries());
        ReviewTask task = taskMapper.findById(payload.taskId());
        int nextRetry = (task == null || task.getRetryCount() == null ? 0 : task.getRetryCount()) + 1;
        String errMsg = truncateError(ex.getMessage());

        if (nextRetry < maxRetries) {
            log.warn("复盘任务 #{} 消费失败（第 {}/{} 次），重新入队重试: {}", payload.taskId(), nextRetry, maxRetries, errMsg);
            taskMapper.updateStatus(payload.taskId(), ReviewTask.STATUS_PENDING, nextRetry, errMsg);
            rabbitTemplate.convertAndSend(RabbitMqConfig.REVIEW_EXCHANGE, RabbitMqConfig.REVIEW_ROUTING_KEY, payload);
            channel.basicAck(deliveryTag, false);
        } else {
            log.error("复盘任务 #{} 重试耗尽（{} 次），basicNack(requeue=false) 路由至死信队列 review.dlq", payload.taskId(), nextRetry, ex);
            taskMapper.updateStatus(payload.taskId(), ReviewTask.STATUS_RUNNING, nextRetry, errMsg);
            channel.basicNack(deliveryTag, false, false);
        }
    }

    private static String truncateError(String msg) {
        if (msg == null || msg.isBlank()) {
            return "复盘任务执行异常";
        }
        return msg.length() <= 500 ? msg : msg.substring(0, 500);
    }
}
