package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.command.SubmitAssessmentAttemptCommand;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Item;
import com.ieltspath.assessment.application.port.ContentPackageProvider.KnowledgePointWeight;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Option;
import com.ieltspath.assessment.application.port.ContentPackageProvider.PackageVersion;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Section;
import com.ieltspath.assessment.application.port.DeletedUserStore;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.infrastructure.messaging.SpeakingGradeCompletedMessagingConfig;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * The Speaking of a placement test sent to grading-service and its answer, through the real outbox, a real RabbitMQ and
 * the real consumer. The test plays grading-service.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:test:gateway", "app.outbox.relay.enabled=true",
        "assessment.placement.speaking-grading.enabled=true",
        "assessment.grading-service.speaking-enabled=true", "assessment.grading-service.max-delivery-attempts=1"
})
class SpeakingThroughGradingServiceIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String REQUESTS = "test.speaking-grading-requests";
    private static final byte[] INTERNAL_KEY = new byte[32];
    static { new SecureRandom().nextBytes(INTERNAL_KEY); }

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    @Container
    static final GenericContainer<?> RABBIT = new GenericContainer<>("rabbitmq:3.13-alpine")
            .withExposedPorts(5672).waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1))
            .withStartupTimeout(Duration.ofMinutes(2));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", () -> RABBIT.getMappedPort(5672));
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(INTERNAL_KEY));
    }

    @MockitoBean ContentPackageProvider content;
    @Autowired StartAssessmentAttemptUseCase start;
    @Autowired SubmitAssessmentAttemptUseCase submit;
    @Autowired DeletedUserStore deletedUsers;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RabbitTemplate broker;
    @Autowired AmqpAdmin admin;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Queue requests = new Queue(REQUESTS, true);
        admin.declareQueue(requests);
        admin.declareBinding(BindingBuilder.bind(requests).to(new TopicExchange(GradingMessaging.EXCHANGE, true, false))
                .with(GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY));
        // Someone must receive Assessment's own events too, or the relay keeps trying them ahead of the requests.
        Queue others = new Queue("test.assessment-events", true);
        admin.declareQueue(others);
        admin.declareBinding(BindingBuilder.bind(others).to(new TopicExchange(AssessmentMessaging.EXCHANGE, true, false))
                .with("#"));
        admin.purgeQueue(REQUESTS);
        admin.purgeQueue(SpeakingGradeCompletedMessagingConfig.DLQ);
    }

    @Test
    void theRecordingsAreSentAndTheResultCarriesTheSpeakingBand() throws Exception {
        UUID attempt = submitted();
        SpeakingGradeRequestedV1 request = nextRequest();

        var data = request.data();
        assertEquals("assessment", data.requester());
        assertEquals(attempt, data.subjectId());
        assertEquals(userId, data.userId());
        assertTrue(data.overallBandRequired());
        assertEquals("Describe your hometown.", data.recordings().getFirst().question());
        assertTrue(data.recordings().getFirst().objectKey().startsWith("speaking/" + userId + "/"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                SpeakingGradingRequestedV1.EVENT_TYPE, attempt.toString()), "Learning is not asked as well");
        assertEquals(0, results(attempt), "the Speaking is still being graded");

        var answer = graded(request, "6.5");
        answer(answer);
        await(() -> results(attempt) == 1);
        assertEquals(0, new BigDecimal("6.5").compareTo(speakingBand(attempt)));

        answer(answer);
        answer(graded(request, "3.0"));
        awaitAnswersTaken();
        assertEquals(1, results(attempt));
        assertEquals("6.5", jdbc.queryForObject("SELECT band::text FROM placement_speaking_grades WHERE attempt_id = ?",
                String.class, attempt), "the first answer is kept");
    }

    @Test
    void aSpeakingTheAiCouldNotGradeGoesToAnExaminer() throws Exception {
        UUID attempt = submitted();

        answer(completed(nextRequest(), "FAILED", "LLM_FAILED", null));
        await(() -> count("SELECT count(*) FROM test_examiner_reviews t WHERE t.attempt_id = ?", attempt) == 1);

        assertEquals("LLM_FAILED", failureCode(attempt));
    }

    @Test
    void aSilentRecordingEndsWithoutAnExaminer() throws Exception {
        UUID attempt = submitted();

        answer(completed(nextRequest(), "FAILED", "NO_SPEECH", null));
        await(() -> results(attempt) == 1);

        assertEquals("NO_SPEECH", failureCode(attempt));
        assertEquals(0, count("SELECT count(*) FROM test_examiner_reviews t WHERE t.attempt_id = ?", attempt));
    }

    @Test
    void theAnswerForADeletedLearnerIsDropped() throws Exception {
        UUID attempt = submitted();
        SpeakingGradeRequestedV1 request = nextRequest();
        deletedUsers.recordDeletion(UUID.randomUUID(), userId, Instant.now());

        answer(graded(request, "6.0"));
        awaitAnswersTaken();

        assertEquals(0, results(attempt));
    }

    @Test
    void anAnswerThatBreaksTheContractIsParked() {
        send("{\"event_type\":\"grading.speaking-completed.v1\",\"data\":{\"status\":\"GRADED\"}}");

        assertNotNull(broker.receive(SpeakingGradeCompletedMessagingConfig.DLQ, WAIT.toMillis()));
    }

    /** A submitted placement test: one Reading question left empty and one recorded Speaking answer. */
    private UUID submitted() {
        UUID version = UUID.randomUUID();
        Item question = new Item(UUID.randomUUID(), 1, "Describe your hometown.", List.<Option>of(),
                Map.of("type", "SPEAKING"), null, BigDecimal.ONE,
                List.of(new KnowledgePointWeight(UUID.randomUUID(), BigDecimal.ONE)));
        Item choice = new Item(UUID.randomUUID(), 1, "Choose A", List.of(new Option("A", "Correct", 1)),
                Map.of("type", "CHOICE", "correct", "A"), null, BigDecimal.ONE,
                List.of(new KnowledgePointWeight(UUID.randomUUID(), BigDecimal.ONE)));
        when(content.findPackageVersion(version)).thenReturn(Optional.of(new PackageVersion(version, UUID.randomUUID(),
                "PLACEMENT_TEST", List.of(
                new Section(UUID.randomUUID(), "Reading", "READING", "Read", 1, null, null, List.of(choice)),
                new Section(UUID.randomUUID(), "Speaking", "SPEAKING", "Answer", 2, null, null, List.of(question))))));
        UUID attempt = start.execute(new StartAssessmentAttemptCommand(userId, version, AttemptMode.STANDARD,
                AttemptChannel.WEB)).id();
        UUID item = jdbc.queryForObject("SELECT i.id FROM attempt_items i JOIN attempt_sections s "
                + "ON s.id = i.attempt_section_id WHERE s.attempt_id = ? AND s.section_snapshot->>'skill' = 'SPEAKING'",
                UUID.class, attempt);
        jdbc.update("INSERT INTO learner_submissions (id, attempt_item_id, user_id, prompt_snapshot, skill, audio_reference, "
                        + "submission_key, status, submitted_at) VALUES (?, ?, ?, '{}', 'SPEAKING', ?, ?, 'SUBMITTED', now())",
                UUID.randomUUID(), item, userId, "speaking/" + userId + "/" + item + ".wav", "speaking-" + item);
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attempt));
        return attempt;
    }

    private SpeakingGradeRequestedV1 nextRequest() throws Exception {
        Message message = broker.receive(REQUESTS, WAIT.toMillis());
        assertNotNull(message, "no request reached grading-service");
        return json.readValue(message.getBody(), SpeakingGradeRequestedV1.class);
    }

    private static SpeakingGradeCompletedV1 graded(SpeakingGradeRequestedV1 request, String band) {
        BigDecimal value = new BigDecimal(band);
        var criteria = List.of("FC", "LR", "GRA", "PR").stream()
                .map(code -> new SpeakingGradeCompletedV1.Criterion(code, value, "ok")).toList();
        return completed(request, "GRADED", null, new SpeakingGradeCompletedV1.Grade(value, criteria, "A fair answer.",
                "IELTS_SPEAKING", 3, "s3", "a".repeat(64), Map.of("overallBand", value), Map.of()));
    }

    private static SpeakingGradeCompletedV1 completed(SpeakingGradeRequestedV1 request, String status, String code,
                                                      SpeakingGradeCompletedV1.Grade grade) {
        var data = request.data();
        return new SpeakingGradeCompletedV1(UUID.randomUUID(), SpeakingGradeCompletedV1.EVENT_TYPE, Instant.now(),
                SpeakingGradeCompletedV1.SOURCE, new SpeakingGradeCompletedV1.Data(request.eventId(), data.requester(),
                data.subjectId(), data.groupId(), data.userId(), status, code, grade));
    }

    private void answer(SpeakingGradeCompletedV1 answer) throws Exception {
        send(json.writeValueAsString(answer));
    }

    private void send(String body) {
        broker.send(GradingMessaging.EXCHANGE, GradingMessaging.speakingCompletedRoutingKey("assessment"),
                MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8)).setContentType("application/json").build());
    }

    /** The answers are consumed in order by one consumer, so a parked marker means every earlier one was handled. */
    private void awaitAnswersTaken() {
        send("{}");
        Message marker = broker.receive(SpeakingGradeCompletedMessagingConfig.DLQ, WAIT.toMillis());
        assertNotNull(marker);
        assertEquals("{}", new String(marker.getBody(), StandardCharsets.UTF_8));
        assertNull(broker.receive(SpeakingGradeCompletedMessagingConfig.DLQ, 100));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant end = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), "the condition was not met in time");
            Thread.sleep(50);
        }
    }

    private BigDecimal speakingBand(UUID attempt) {
        return jdbc.queryForObject("SELECT s.band FROM skill_scores s JOIN assessment_results r ON r.id = s.result_id "
                + "WHERE r.attempt_id = ? AND s.skill = 'SPEAKING'", BigDecimal.class, attempt);
    }

    private String failureCode(UUID attempt) {
        return jdbc.queryForObject("SELECT failure_code FROM placement_speaking_grades WHERE attempt_id = ?", String.class,
                attempt);
    }

    private int results(UUID attempt) {
        return count("SELECT count(*) FROM assessment_results WHERE attempt_id = ? AND status = 'COMPLETED'", attempt);
    }

    private int count(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count == null ? 0 : count;
    }
}
