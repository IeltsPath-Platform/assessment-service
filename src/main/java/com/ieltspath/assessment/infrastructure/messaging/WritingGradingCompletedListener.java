package com.ieltspath.assessment.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.DeletedUserStore;
import com.ieltspath.assessment.application.service.WritingGradingContract;
import com.ieltspath.assessment.application.usecase.ApplyEssayGradingResultUseCase;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Takes the answers of grading-service, and acknowledges each only once the essay and its attempt are updated. */
@Component
public class WritingGradingCompletedListener {
    private static final Logger log = LoggerFactory.getLogger(WritingGradingCompletedListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(
            WritingGradingCompletedMessagingConfig.QUEUE, WritingGradingCompletedMessagingConfig.DLX,
            WritingGradingCompletedMessagingConfig.DLQ, "x-assessment-failure");

    private final ObjectMapper json;
    private final ApplyEssayGradingResultUseCase results;
    private final DeletedUserStore deletedUsers;
    private final int maxAttempts;

    public WritingGradingCompletedListener(ObjectMapper json, ApplyEssayGradingResultUseCase results,
                                           DeletedUserStore deletedUsers,
                                           @Value("${assessment.grading-service.max-delivery-attempts:5}")
                                           int maxAttempts) {
        this.json = json;
        this.results = results;
        this.deletedUsers = deletedUsers;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = WritingGradingCompletedMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${assessment.grading-service.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        WritingGradingCompletedV1 answer;
        try {
            answer = json.readValue(message.getBody(), WritingGradingCompletedV1.class);
            validate(answer);
        } catch (IOException | RuntimeException invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            if (!deletedUsers.isDeleted(answer.data().userId())) {
                // An answer sent again keeps its event id, so it is applied once.
                results.apply(answer.eventId(), WritingGradingContract.toResult(answer.data()));
            }
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Writing grading answer could not be applied: requestId={}, attempt={}, errorType={}",
                    answer.data().requestId(), attempt, failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private static void validate(WritingGradingCompletedV1 answer) {
        var data = answer.data();
        boolean valid = answer.eventId() != null && WritingGradingCompletedV1.EVENT_TYPE.equals(answer.eventType())
                && data != null && data.subjectId() != null && data.groupId() != null && data.userId() != null
                && (WritingGradingCompletedV1.FAILED.equals(data.status())
                || WritingGradingCompletedV1.GRADED.equals(data.status()) && data.grade() != null);
        if (!valid) throw new IllegalArgumentException("invalid Writing grading answer");
    }
}
