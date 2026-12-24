package com.ieltspath.assessment.infrastructure.messaging;

import com.ieltspath.commonoutbox.OutboxPublisher;
import com.ieltspath.commonoutbox.OutboxRecord;
import com.ieltspath.commonoutbox.UnpublishableEventException;
import com.ieltspath.events.assessment.AssessmentCompletedV2;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.HumanReviewCompletedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AssessmentOutboxPublisherTest {
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final OutboxPublisher publisher = new AssessmentOutboxConfig().assessmentOutboxPublisher(rabbit, Duration.ofSeconds(1));

    private void brokerAcknowledges() {
        doAnswer(invocation -> {
            invocation.<CorrelationData>getArgument(3).getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    private static OutboxRecord event(String type, String correlationId) {
        return new OutboxRecord(UUID.randomUUID(), type, "{}", Instant.now(), 0, correlationId, null,
                Map.of("aggregate_id", "aggregate-1"));
    }

    @Test
    void sendsHeaderWhenRowHasCorrelationId() {
        brokerAcknowledges();
        ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);

        publisher.publish(event(AssessmentCompletedV2.EVENT_TYPE, "req-assessment"));

        verify(rabbit).send(anyString(), anyString(), message.capture(), any(CorrelationData.class));
        assertThat(message.getValue().getMessageProperties().<String>getHeader("x-correlation-id")).isEqualTo("req-assessment");
        assertThat(message.getValue().getMessageProperties().<String>getHeader("aggregate_id")).isEqualTo("aggregate-1");
        assertThat(message.getValue().getMessageProperties().<String>getHeader("event_type"))
                .isEqualTo(AssessmentCompletedV2.EVENT_TYPE);
    }

    @Test
    void omitsHeaderWhenRowHasNone() {
        brokerAcknowledges();
        ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);

        publisher.publish(event(AssessmentCompletedV2.EVENT_TYPE, null));

        verify(rabbit).send(anyString(), anyString(), message.capture(), any(CorrelationData.class));
        assertThat(message.getValue().getMessageProperties().<String>getHeader("x-correlation-id")).isNull();
    }

    @Test
    void routesTheExaminersGradeToLearningOnTheAssessmentExchange() {
        brokerAcknowledges();

        publisher.publish(event(HumanReviewCompletedV1.EVENT_TYPE, null));

        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq(AssessmentMessaging.HUMAN_REVIEW_COMPLETED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void routesAnEssayToGradingServiceOnTheGradingExchange() {
        brokerAcknowledges();

        publisher.publish(event(WritingGradingRequestedV1.EVENT_TYPE, null));

        verify(rabbit).send(eq(GradingMessaging.EXCHANGE), eq(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void routesTheSpeakingOfATestToGradingServiceOnTheGradingExchange() {
        brokerAcknowledges();

        publisher.publish(event(SpeakingGradeRequestedV1.EVENT_TYPE, null));

        verify(rabbit).send(eq(GradingMessaging.EXCHANGE), eq(GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void routesPoolDigestsToNotification() {
        brokerAcknowledges();
        publisher.publish(event("assessment.grading-pool-waiting.v1", null));
        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq("assessment.grading-pool-waiting.v1"),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void everyKnownEventTypeHasARouteAndAnUnknownOneIsFailedAtOnce() {
        brokerAcknowledges();
        AssessmentOutboxConfig.ROUTING_KEYS.keySet().forEach(type -> publisher.publish(event(type, null)));

        assertThatThrownBy(() -> publisher.publish(event("Mystery.v1", null))).isInstanceOf(UnpublishableEventException.class);
        verify(rabbit, never()).send(eq(AssessmentMessaging.EXCHANGE), eq("Mystery.v1"), any(Message.class),
                any(CorrelationData.class));
    }
}
