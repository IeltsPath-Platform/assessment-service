package com.ieltspath.assessment.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.DeletedUserStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.AttemptGradingRouter;
import com.ieltspath.assessment.application.service.SpeakingGradeContract;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Takes the Speaking answers of grading-service, and acknowledges each only once the grade and its attempt are updated. */
@Component
public class SpeakingGradeCompletedListener {
    private static final Logger log = LoggerFactory.getLogger(SpeakingGradeCompletedListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(SpeakingGradeCompletedMessagingConfig.QUEUE,
            SpeakingGradeCompletedMessagingConfig.DLX, SpeakingGradeCompletedMessagingConfig.DLQ, "x-assessment-failure");

    private final ObjectMapper json;
    private final PlacementSpeakingGradeStore grades;
    private final AttemptGradingRouter grading;
    private final DeletedUserStore deletedUsers;
    private final int maxAttempts;

    public SpeakingGradeCompletedListener(ObjectMapper json, PlacementSpeakingGradeStore grades,
                                          AttemptGradingRouter grading, DeletedUserStore deletedUsers,
                                          @Value("${assessment.grading-service.max-delivery-attempts:5}")
                                          int maxAttempts) {
        this.json = json;
        this.grades = grades;
        this.grading = grading;
        this.deletedUsers = deletedUsers;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = SpeakingGradeCompletedMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${assessment.grading-service.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        SpeakingGradeCompletedV1 answer;
        try {
            answer = json.readValue(message.getBody(), SpeakingGradeCompletedV1.class);
            validate(answer);
        } catch (IOException | RuntimeException invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            if (!deletedUsers.isDeleted(answer.data().userId())) {
                // The first answer is kept. The attempt is completed either way: the last try may have stopped in between.
                grades.complete(answer.eventId(), answer.occurredAt(), SpeakingGradeContract.toResult(answer));
                grading.completeIfGraded(answer.data().subjectId());
            }
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Speaking grading answer could not be applied: requestId={}, attempt={}, errorType={}",
                    answer.data().requestId(), attempt, failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private static void validate(SpeakingGradeCompletedV1 answer) {
        var data = answer.data();
        boolean valid = answer.eventId() != null && answer.occurredAt() != null
                && SpeakingGradeCompletedV1.EVENT_TYPE.equals(answer.eventType())
                && data != null && data.subjectId() != null && data.userId() != null
                && (SpeakingGradeCompletedV1.FAILED.equals(data.status())
                || SpeakingGradeCompletedV1.GRADED.equals(data.status()) && data.grade() != null);
        if (!valid) throw new IllegalArgumentException("invalid Speaking grading answer");
    }
}
