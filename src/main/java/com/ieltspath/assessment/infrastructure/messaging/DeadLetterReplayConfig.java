package com.ieltspath.assessment.infrastructure.messaging;

import com.ieltspath.commonobservability.DeadLetterMeterBinder;
import com.ieltspath.events.messaging.DeadLetterReplayer;
import com.ieltspath.events.messaging.DeadLetterRoute;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.stream.Collectors;

/** The dead-letter queues Assessment consumes from, and where their messages go back to when an operator replays them. */
@Configuration
public class DeadLetterReplayConfig {

    @Bean
    DeadLetterReplayer assessmentDeadLetterReplayer(ConnectionFactory connectionFactory, AmqpAdmin amqpAdmin) {
        // None of these listeners reads the routing key, so a replay goes straight back to the one queue that failed.
        return new DeadLetterReplayer(connectionFactory, amqpAdmin, List.of(
                DeadLetterRoute.toQueue(StaffDirectoryMessagingConfig.DLQ, StaffDirectoryMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(EssayGradingCompletedMessagingConfig.DLQ, EssayGradingCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(WritingGradingCompletedMessagingConfig.DLQ,
                        WritingGradingCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(SpeakingGradeCompletedMessagingConfig.DLQ,
                        SpeakingGradeCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(PlacementSpeakingCompletedMessagingConfig.DLQ,
                        PlacementSpeakingCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(UserDeletionMessagingConfig.DEAD_LETTER_QUEUE, UserDeletionMessagingConfig.QUEUE)));
    }

    @Bean
    MeterBinder assessmentDeadLetterMetrics(DeadLetterReplayer replayer) {
        return new DeadLetterMeterBinder(replayer.routes().stream().map(DeadLetterRoute::deadLetterQueue).toList(),
                () -> replayer.counts().stream().collect(Collectors.toMap(
                        count -> count.deadLetterQueue(), count -> count.messages(), (left, right) -> right)));
    }
}
