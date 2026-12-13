package com.ieltspath.assessment.api.exception;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyAndUnexpectedErrorMappingTest {
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/assessments/attempts/1/submit");

    @Test
    void aSpringOptimisticLockFailureIsAConflictInVietnamese() {
        var response = new GlobalExceptionHandler().conflict(
                new ObjectOptimisticLockingFailureException(Object.class, "id"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().message()).contains("Vui lòng tải lại");
    }

    @Test
    void anUnexpectedFailureStaysA500ButIsLoggedAtErrorLevel() {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            var response = new GlobalExceptionHandler().generic(new IllegalStateException("boom"), request);

            assertThat(response.getStatusCode().value()).isEqualTo(500);
            assertThat(appender.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage()).contains("/api/assessments/attempts/1/submit");
                assertThat(event.getThrowableProxy().getClassName()).isEqualTo(IllegalStateException.class.getName());
            });
        } finally {
            logger.detachAppender(appender);
        }
    }
}
