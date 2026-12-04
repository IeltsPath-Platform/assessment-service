package com.ieltspath.assessment.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.events.messaging.UserDeletedMessageHandler;
import com.ieltspath.assessment.application.usecase.RecordUserDeletionUseCase;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class UserDeletedListener {
    private static final String FAILURE_HEADER = "x-assessment-failure";

    private final UserDeletedMessageHandler handler;

    public UserDeletedListener(ObjectMapper json, RecordUserDeletionUseCase recordDeletion,
                               @Value("${assessment.messaging.max-delivery-attempts:5}") int maxAttempts) {
        this.handler = new UserDeletedMessageHandler(json, recordDeletion::execute, new DeadLetterParking(
                UserDeletionMessagingConfig.QUEUE, UserDeletionMessagingConfig.DEAD_LETTER_EXCHANGE,
                UserDeletionMessagingConfig.DEAD_LETTER_QUEUE, FAILURE_HEADER), maxAttempts);
    }

    @RabbitListener(queues = UserDeletionMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${assessment.messaging.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        handler.handle(message, channel);
    }
}
