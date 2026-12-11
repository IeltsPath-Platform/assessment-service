package com.ieltspath.assessment.infrastructure.messaging;

import com.ieltspath.events.messaging.MessageHeaders;
import com.ieltspath.events.user.StaffDirectoryMessaging;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StaffDirectoryMessagingConfigTest {
    private final StaffDirectoryMessagingConfig config=new StaffDirectoryMessagingConfig();

    @Test void retryTopologyUsesTtlAndRoutesRejectionsToRegisteredDlq() {
        var topology=config.staffDirectoryTopology(12345);
        Map<String,Queue> queues=topology.getDeclarablesByType(Queue.class).stream()
                .collect(Collectors.toMap(Queue::getName,Function.identity()));
        assertEquals(3,queues.size());
        assertTrue(queues.values().stream().allMatch(Queue::isDurable));
        assertEquals(Map.of("x-dead-letter-exchange",StaffDirectoryMessagingConfig.DLX,
                "x-dead-letter-routing-key",StaffDirectoryMessagingConfig.DLQ),queues.get(StaffDirectoryMessagingConfig.QUEUE).getArguments());
        assertEquals(Map.of("x-message-ttl",12345,"x-dead-letter-exchange",StaffDirectoryMessaging.EXCHANGE,
                "x-dead-letter-routing-key",StaffDirectoryMessaging.CHANGED_ROUTING_KEY),queues.get(StaffDirectoryMessagingConfig.RETRY_QUEUE).getArguments());
        assertTrue(queues.get(StaffDirectoryMessagingConfig.DLQ).getArguments().isEmpty());
        var bindings=topology.getDeclarablesByType(Binding.class);
        assertEquals(2,bindings.size());
        assertTrue(bindings.stream().anyMatch(b->b.getDestination().equals(StaffDirectoryMessagingConfig.QUEUE)
                && b.getExchange().equals(StaffDirectoryMessaging.EXCHANGE) && b.getRoutingKey().equals(StaffDirectoryMessaging.CHANGED_ROUTING_KEY)));
        assertTrue(bindings.stream().anyMatch(b->b.getDestination().equals(StaffDirectoryMessagingConfig.DLQ)
                && b.getExchange().equals(StaffDirectoryMessagingConfig.DLX) && b.getRoutingKey().equals(StaffDirectoryMessagingConfig.DLQ)));
    }

    @Test void startupRejectsMissingPublisherConfirms() {
        var connection=mock(CachingConnectionFactory.class);
        var rabbit=mock(RabbitTemplate.class);
        when(rabbit.getConnectionFactory()).thenReturn(connection);
        var retry=config.staffDirectoryRetry(rabbit,5);
        assertThrows(IllegalStateException.class,retry::afterPropertiesSet);
        when(connection.isPublisherConfirms()).thenReturn(true);
        assertDoesNotThrow(retry::afterPropertiesSet);
    }

    @Test void maximumAttemptsIncludesTheOriginalDelivery() {
        var rabbit=mock(RabbitTemplate.class);
        var original=new Message(new byte[0],new MessageProperties());
        original.getMessageProperties().setHeader(MessageHeaders.RETRY_COUNT,4);
        assertThrows(AmqpRejectAndDontRequeueException.class,
                ()->config.staffDirectoryRetry(rabbit,5).retryLater(original,new IllegalStateException()));
        verifyNoInteractions(rabbit);
    }
}
