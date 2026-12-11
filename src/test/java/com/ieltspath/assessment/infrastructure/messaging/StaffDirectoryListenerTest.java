package com.ieltspath.assessment.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.StaffDirectoryProjection;
import com.ieltspath.events.messaging.MessageHeaders;
import com.ieltspath.events.messaging.MessageRetry;
import com.ieltspath.events.user.StaffDirectoryChangedV1;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StaffDirectoryListenerTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final StaffDirectoryProjection projection=mock(StaffDirectoryProjection.class);
    private final RabbitTemplate rabbit=mock(RabbitTemplate.class);
    private final Channel channel=mock(Channel.class);
    private final StaffDirectoryChangedV1 event=new StaffDirectoryChangedV1(
            UUID.randomUUID(),UUID.randomUUID(),"Đặng Hồng",false,3,Instant.now());

    private StaffDirectoryListener listener(Duration timeout) {
        return new StaffDirectoryListener(json,projection,
                new MessageRetry(rabbit,StaffDirectoryMessagingConfig.RETRY_QUEUE,4,timeout));
    }
    private Message message(byte[] body) {
        var properties=new MessageProperties();
        properties.setDeliveryTag(42);
        properties.setHeader("X-Correlation-Id","directory-test");
        return new Message(body,properties);
    }
    private Message valid() throws Exception { return message(json.writeValueAsBytes(event)); }

    @Test void acknowledgesOnlyAfterApplyingTheEvent() throws Exception {
        listener(Duration.ofSeconds(1)).onMessage(valid(),channel);
        var order=inOrder(projection,channel);
        order.verify(projection).apply(event);
        order.verify(channel).basicAck(42,false);
        verifyNoMoreInteractions(channel);
        verifyNoInteractions(rabbit);
    }

    @Test void retryWaitsForPublisherConfirmationBeforeAcknowledgingOriginal() throws Exception {
        doThrow(new IllegalStateException("database unavailable")).when(projection).apply(event);
        var confirmation=new AtomicReference<CorrelationData>();
        var published=new CountDownLatch(1);
        Message original=valid();
        doAnswer(call->{
            confirmation.set(call.getArgument(3));
            assertEquals(original,call.getArgument(2));
            published.countDown();
            return null;
        }).when(rabbit).send(eq(""),eq(StaffDirectoryMessagingConfig.RETRY_QUEUE),same(original),any(CorrelationData.class));
        var delivery=CompletableFuture.runAsync(()->{
            try { listener(Duration.ofSeconds(20)).onMessage(original,channel); }
            catch(Exception failure) { throw new RuntimeException(failure); }
        });
        try {
            assertTrue(published.await(10,TimeUnit.SECONDS));
            assertFalse(delivery.isDone());
            verifyNoInteractions(channel);
            confirmation.get().getFuture().complete(new CorrelationData.Confirm(true,null));
            delivery.get(10,TimeUnit.SECONDS);
            verify(channel).basicAck(42,false);
            verifyNoMoreInteractions(channel);
            assertEquals(1,MessageRetry.retries(original));
            assertEquals("directory-test",original.getMessageProperties().getHeader("X-Correlation-Id"));
        } finally {
            if(confirmation.get()!=null) confirmation.get().getFuture().complete(new CorrelationData.Confirm(false,"test cleanup"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"send-failure","negative-confirm","missing-confirm"})
    void failedRetryLeavesOriginalUnacknowledged(String failure) throws Exception {
        doThrow(new IllegalStateException("database unavailable")).when(projection).apply(event);
        Message original=valid();
        original.getMessageProperties().setHeader(MessageHeaders.RETRY_COUNT,2);
        doAnswer(call->{
            verifyNoInteractions(channel);
            if(failure.equals("send-failure")) throw new AmqpException("broker unavailable");
            if(failure.equals("negative-confirm")) {
                CorrelationData confirmation=call.getArgument(3);
                confirmation.getFuture().complete(new CorrelationData.Confirm(false,"refused"));
            }
            return null;
        }).when(rabbit).send(eq(""),eq(StaffDirectoryMessagingConfig.RETRY_QUEUE),same(original),any(CorrelationData.class));
        assertThrows(AmqpException.class,()->listener(Duration.ofMillis(50)).onMessage(original,channel));
        assertEquals(2,MessageRetry.retries(original));
        verifyNoInteractions(channel);
    }

    @Test void exhaustedAttemptsAreConfirmedInDlqBeforeOriginalAck() throws Exception {
        doThrow(new IllegalStateException("database unavailable")).when(projection).apply(event);
        Message original=valid();
        original.getMessageProperties().setHeader(MessageHeaders.RETRY_COUNT,4);
        listener(Duration.ofSeconds(1)).onMessage(original,channel);
        assertParked(original,"delivery attempts exhausted");
        verifyNoInteractions(rabbit);
    }

    @ParameterizedTest @ValueSource(strings={"not-json","null","{}","{\"revision\":0}"})
    void contractFailuresAreParkedWithoutApplyingOrRetrying(String payload) throws Exception {
        Message invalid=message(payload.getBytes(StandardCharsets.UTF_8));
        listener(Duration.ofSeconds(1)).onMessage(invalid,channel);
        assertParked(invalid,"contract violation");
        verifyNoInteractions(projection,rabbit);
    }

    @Test void deletionWithNameIsAContractFailure() throws Exception {
        Message invalid=message(json.writeValueAsBytes(new StaffDirectoryChangedV1(
                event.eventId(),event.userId(),"Tên đã xóa",true,4,event.occurredAt())));
        listener(Duration.ofSeconds(1)).onMessage(invalid,channel);
        assertParked(invalid,"contract violation");
        verifyNoInteractions(projection,rabbit);
    }

    private void assertParked(Message original,String reason) throws Exception {
        var properties=org.mockito.ArgumentCaptor.forClass(AMQP.BasicProperties.class);
        var order=inOrder(channel);
        order.verify(channel).confirmSelect();
        order.verify(channel).basicPublish(eq(StaffDirectoryMessagingConfig.DLX),eq(StaffDirectoryMessagingConfig.DLQ),
                eq(true),properties.capture(),eq(original.getBody()));
        order.verify(channel).waitForConfirmsOrDie(anyLong());
        order.verify(channel).basicAck(42,false);
        assertEquals(reason,properties.getValue().getHeaders().get("x-assessment-failure"));
        verifyNoMoreInteractions(channel);
    }
}
