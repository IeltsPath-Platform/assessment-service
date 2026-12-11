package com.ieltspath.assessment.infrastructure.messaging;
import com.ieltspath.events.user.StaffDirectoryMessaging;
import com.ieltspath.events.messaging.MessageRetry;
import com.ieltspath.events.messaging.RetryTopology;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
@Configuration
public class StaffDirectoryMessagingConfig {
    public static final String QUEUE="assessment.staff-directory-changed.v1";
    public static final String RETRY_QUEUE=QUEUE+".retry";
    public static final String DLX="assessment.staff-directory.dlx";
    public static final String DLQ=QUEUE+".dlq";
    @Bean Declarables staffDirectoryTopology(@Value("${assessment.messaging.retry-delay-ms:30000}") long delay) {
        var events=new TopicExchange(StaffDirectoryMessaging.EXCHANGE,true,false);
        return RetryTopology.of(new RetryTopology.Names(QUEUE,RETRY_QUEUE,DLQ,DLX),delay,
                events,StaffDirectoryMessaging.CHANGED_ROUTING_KEY);
    }
    @Bean MessageRetry staffDirectoryRetry(RabbitTemplate rabbit,
            @Value("${assessment.messaging.max-delivery-attempts:5}") int maxAttempts) {
        return new MessageRetry(rabbit,RETRY_QUEUE,Math.max(0,maxAttempts-1));
    }
}
