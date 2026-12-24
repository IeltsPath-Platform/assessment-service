package com.ieltspath.assessment.infrastructure.messaging;

import com.ieltspath.commonoutbox.AmqpOutboxPublisher;
import com.ieltspath.commonoutbox.JdbcOutboxStore;
import com.ieltspath.commonoutbox.OutboxPublisher;
import com.ieltspath.commonoutbox.OutboxStore;
import com.ieltspath.events.assessment.AssessmentCompletedV2;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.events.assessment.GradingCompletedV1;
import com.ieltspath.events.assessment.GradingDueSoonV1;
import com.ieltspath.events.assessment.GradingExpiryV1;
import com.ieltspath.events.assessment.GradingOverdueV1;
import com.ieltspath.events.assessment.GradingPoolWaitingV1;
import com.ieltspath.events.assessment.GradingRequestedV1;
import com.ieltspath.events.assessment.HumanReviewCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.Map;

/** What assessment-service tells the shared outbox relay: its table, and the routing key of each event type. */
@Configuration
class AssessmentOutboxConfig {
    /** The events that go out on Assessment's own exchange. */
    static final Map<String, String> ROUTING_KEYS = Map.of(
            AssessmentCompletedV2.EVENT_TYPE, AssessmentMessaging.COMPLETED_ROUTING_KEY,
            GradingOverdueV1.EVENT_TYPE, AssessmentMessaging.GRADING_OVERDUE_ROUTING_KEY,
            GradingPoolWaitingV1.EVENT_TYPE, AssessmentMessaging.GRADING_POOL_WAITING_ROUTING_KEY,
            GradingExpiryV1.EVENT_TYPE, AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY,
            GradingDueSoonV1.EVENT_TYPE, AssessmentMessaging.GRADING_DUE_SOON_ROUTING_KEY,
            GradingRequestedV1.EVENT_TYPE, AssessmentMessaging.GRADING_REQUESTED_ROUTING_KEY,
            GradingCompletedV1.EVENT_TYPE, AssessmentMessaging.GRADING_COMPLETED_ROUTING_KEY,
            HumanReviewCompletedV1.EVENT_TYPE, AssessmentMessaging.HUMAN_REVIEW_COMPLETED_ROUTING_KEY,
            SpeakingGradingRequestedV1.EVENT_TYPE, AssessmentMessaging.SPEAKING_GRADING_REQUESTED_ROUTING_KEY,
            EssayGradingRequestedV1.EVENT_TYPE, AssessmentMessaging.ESSAY_GRADING_REQUESTED_ROUTING_KEY);

    @Bean
    OutboxStore assessmentOutboxStore(JdbcTemplate jdbc) {
        return new JdbcOutboxStore(jdbc, "outbox_events", JdbcOutboxStore.Options.none().withExtraColumns("aggregate_id"));
    }

    @Bean
    OutboxPublisher assessmentOutboxPublisher(RabbitTemplate rabbitTemplate,
                                              @Value("${app.outbox.relay.confirm-timeout:PT5S}") Duration confirmTimeout) {
        return new AmqpOutboxPublisher(rabbitTemplate, event -> {
            if (WritingGradingRequestedV1.EVENT_TYPE.equals(event.eventType())) {
                return new AmqpOutboxPublisher.Route(GradingMessaging.EXCHANGE,
                        GradingMessaging.WRITING_REQUESTED_ROUTING_KEY, event.eventType());
            }
            if (SpeakingGradeRequestedV1.EVENT_TYPE.equals(event.eventType())) {
                return new AmqpOutboxPublisher.Route(GradingMessaging.EXCHANGE,
                        GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY, event.eventType());
            }
            String routingKey = ROUTING_KEYS.get(event.eventType());
            return routingKey == null ? null
                    : new AmqpOutboxPublisher.Route(AssessmentMessaging.EXCHANGE, routingKey, event.eventType());
        }, confirmTimeout, (builder, event) -> builder.setHeader("event_type", event.eventType())
                .setHeader("aggregate_id", event.extra().get("aggregate_id")));
    }
}
