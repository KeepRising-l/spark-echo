package com.ray.sparkecho.server.review;

import com.rabbitmq.client.Channel;
import com.ray.sparkecho.server.config.RabbitMqConfig;
import com.ray.sparkecho.server.review.dto.ReviewMessage;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import com.ray.sparkecho.server.review.mapper.ReviewTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 死信队列（review.dlq）兜底消费者：将耗尽重试的任务明确落库为 FAILED，方便排查与人工重跑。
 */
@Component
public class ReviewDlqConsumer {

    private static final Logger log = LoggerFactory.getLogger(ReviewDlqConsumer.class);

    private final ReviewTaskMapper taskMapper;

    public ReviewDlqConsumer(ReviewTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    @RabbitListener(queues = RabbitMqConfig.REVIEW_DLQ)
    public void onDeadLetter(ReviewMessage payload, Message rawMessage, Channel channel) throws IOException {
        long deliveryTag = rawMessage.getMessageProperties().getDeliveryTag();
        try {
            if (payload != null && payload.taskId() != null) {
                ReviewTask task = taskMapper.findById(payload.taskId());
                int retries = (task == null || task.getRetryCount() == null) ? 0 : task.getRetryCount();
                String reason = (task != null && task.getErrorMsg() != null && !task.getErrorMsg().isBlank())
                        ? task.getErrorMsg()
                        : "消费重试耗尽进入死信队列";
                taskMapper.updateStatus(payload.taskId(), ReviewTask.STATUS_FAILED, retries, reason);
                log.error("死信队列已将复盘任务 #{} 标记为 FAILED: {}", payload.taskId(), reason);
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            log.error("处理复盘死信消息异常", ex);
            channel.basicAck(deliveryTag, false);
        }
    }
}
