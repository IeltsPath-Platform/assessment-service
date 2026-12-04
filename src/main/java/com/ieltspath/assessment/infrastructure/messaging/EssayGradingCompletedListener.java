package com.ieltspath.assessment.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.usecase.ApplyEssayGradingResultUseCase;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

/** Applies one essay grading result idempotently and acks only after the result transaction commits. */
@Component
public class EssayGradingCompletedListener {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingCompletedListener.class);
    private static final String FAILURE_HEADER = "x-assessment-failure";
    private static final DeadLetterParking PARKING = new DeadLetterParking(
            EssayGradingCompletedMessagingConfig.QUEUE, EssayGradingCompletedMessagingConfig.DLX,
            EssayGradingCompletedMessagingConfig.DLQ, FAILURE_HEADER);
    private final ObjectMapper json;
    private final ApplyEssayGradingResultUseCase results;
    private final int maxAttempts;
    private com.ieltspath.assessment.application.port.DeletedUserStore deletedUsers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDeletedUsers(com.ieltspath.assessment.application.port.DeletedUserStore deletedUsers) {
        this.deletedUsers = deletedUsers;
    }

    public EssayGradingCompletedListener(ObjectMapper json, ApplyEssayGradingResultUseCase results,
                                         @Value("${assessment.essay-grading.max-delivery-attempts:5}") int maxAttempts) {
        this.json = json; this.results = results; this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = EssayGradingCompletedMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${assessment.essay-grading.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        EssayGradingCompletedV1 event;
        try {
            event = json.readValue(message.getBody(), EssayGradingCompletedV1.class);
            if (event.eventId() == null || !EssayGradingCompletedV1.EVENT_TYPE.equals(event.eventType())
                    || event.data() == null || event.data().attemptId() == null || event.data().userId() == null
                    || event.data().items().isEmpty()
                    || event.data().items().stream().anyMatch(item -> item.attemptItemId() == null
                            || !List.of("GRADED", "FAILED").contains(item.status())
                            || "GRADED".equals(item.status()) && item.band() == null)) {
                throw new IllegalArgumentException("invalid Writing grading contract");
            }
        } catch (Exception invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            if (deletedUsers != null && deletedUsers.isDeleted(event.data().userId())) {
                channel.basicAck(tag, false);
                return;
            }
            results.apply(event.eventId(), event.data());
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Essay grading result failed: eventId={}, attempt={}, errorType={}", event.eventId(), attempt,
                    failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

}
