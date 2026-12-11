package com.ieltspath.assessment.infrastructure.messaging;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.StaffDirectoryProjection;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.events.messaging.MessageRetry;
import com.ieltspath.events.user.StaffDirectoryChangedV1;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import java.io.IOException;
@Component
public class StaffDirectoryListener {
    private final ObjectMapper json;
    private final StaffDirectoryProjection projection;
    private final MessageRetry retry;
    private static final DeadLetterParking PARKING=new DeadLetterParking(StaffDirectoryMessagingConfig.QUEUE,
            StaffDirectoryMessagingConfig.DLX,StaffDirectoryMessagingConfig.DLQ,"x-assessment-failure");
    public StaffDirectoryListener(ObjectMapper json,StaffDirectoryProjection projection,
            @Qualifier("staffDirectoryRetry") MessageRetry retry) { this.json=json;this.projection=projection;this.retry=retry; }
    @RabbitListener(queues=StaffDirectoryMessagingConfig.QUEUE,ackMode="MANUAL",autoStartup="${assessment.messaging.consumer-enabled:true}")
    public void onMessage(Message message,Channel channel) throws IOException {
        StaffDirectoryChangedV1 event;
        try {
            event=json.readValue(message.getBody(),StaffDirectoryChangedV1.class);
            if(event.eventId()==null||event.userId()==null||event.occurredAt()==null||event.revision()<1
                    ||event.deleted()&&event.displayName()!=null||event.displayName()!=null&&event.displayName().length()>255)
                throw new IllegalArgumentException("Dữ liệu thay đổi tên nhân viên không hợp lệ.");
        } catch(Exception invalid) { PARKING.park(message,channel,"contract violation");return; }
        try { projection.apply(event); }
        catch(RuntimeException failure) {
            try { retry.retryLater(message,failure); }
            catch(AmqpRejectAndDontRequeueException exhausted) {
                PARKING.park(message,channel,"delivery attempts exhausted");
                return;
            }
        }
        // A failed retry confirmation propagates before reaching this ACK.
        channel.basicAck(message.getMessageProperties().getDeliveryTag(),false);
    }
}
