package com.ieltspath.assessment.infrastructure.messaging;

import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.GradingCompletedTopology;
import com.ieltspath.events.assessment.HumanReviewCompletedTopology;
import com.ieltspath.events.assessment.GradingDueSoonTopology;
import com.ieltspath.events.assessment.GradingExpiryLearningTopology;
import com.ieltspath.events.assessment.GradingExpiryRefundTopology;
import com.ieltspath.events.assessment.GradingExpiryTopology;
import com.ieltspath.events.assessment.GradingOverdueTopology;
import com.ieltspath.events.assessment.GradingPoolWaitingTopology;
import com.ieltspath.events.assessment.GradingRequestedTopology;

import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Assessment owns the exchange it publishes to; consumers declare and bind their own queues.
 */
@Configuration
@EnableScheduling
public class AssessmentMessagingConfiguration {

    /**
     * The exchange name is the shared constant, not a property: the grading queues are bound to the same constant in both
     * services, so a different name here would publish where no queue listens.
     */
    @Bean
    TopicExchange assessmentEventsExchange() {
        return new TopicExchange(AssessmentMessaging.EXCHANGE, true, false);
    }

    /**
     * The four grading notice queues Assessment also declares (the exception to the rule that a consumer owns its queues): the
     * notices must reach a queue even if Notification has never started. Notification declares the very same queues from the
     * same helpers, and both bind them to {@link AssessmentMessaging#EXCHANGE}, so a different exchange name in configuration
     * can never separate a queue from the messages meant for it. This one is for the late-examiner notices.
     */
    @Bean
    Declarables gradingOverdueTopology() {
        return GradingOverdueTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    @Bean
    Declarables gradingPoolWaitingTopology() {
        return GradingPoolWaitingTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, for the learner's "this review will be closed" and "was closed" notices. */
    @Bean
    Declarables gradingExpiryTopology() {
        return GradingExpiryTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, for Access's queue: a refund event published before Access ever started must still wait for it. */
    @Bean
    Declarables gradingExpiryRefundTopology() {
        return GradingExpiryRefundTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, for Learning's queue: a closure published before Learning ever started must still wait for it. */
    @Bean
    Declarables gradingExpiryLearningTopology() {
        return GradingExpiryLearningTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, and the same fixed exchange, for the examiner's "will be late soon" reminders. */
    @Bean
    Declarables gradingDueSoonTopology() {
        return GradingDueSoonTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, and the same fixed exchange, for the examiner's "a learner chose you" notices. */
    @Bean
    Declarables gradingRequestedTopology() {
        return GradingRequestedTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, and the same fixed exchange, for the learner's "your essay was graded" notices. */
    @Bean
    Declarables gradingCompletedTopology() {
        return GradingCompletedTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** Same reason, and the same fixed exchange, for Learning's "examiner finished a Writing review" queue. */
    @Bean
    Declarables humanReviewCompletedTopology() {
        return HumanReviewCompletedTopology.declarables(AssessmentMessaging.EXCHANGE);
    }
}
