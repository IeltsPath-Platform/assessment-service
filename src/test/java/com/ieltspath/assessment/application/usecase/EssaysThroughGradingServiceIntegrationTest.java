package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand;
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
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.assessment.infrastructure.messaging.WritingGradingCompletedMessagingConfig;
import com.ieltspath.events.assessment.AssessmentCompletedV2;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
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
 * The essays of a test sent to grading-service and their answers, through the real outbox, a real RabbitMQ and the real
 * consumer. The test plays grading-service: it reads the requests from a queue of its own and answers them.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:test:gateway", "app.outbox.relay.enabled=true",
        "assessment.grading-service.writing-enabled=true", "assessment.grading-service.max-delivery-attempts=1"
})
class EssaysThroughGradingServiceIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String REQUESTS = "test.writing-grading-requests";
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
    @Autowired CreateLearnerSubmissionUseCase createSubmission;
    @Autowired SubmitAssessmentAttemptUseCase submit;
    @Autowired ResendSilentEssayGradingUseCase resend;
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
                .with(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY));
        // Someone must receive Assessment's own events too, or the relay keeps trying them ahead of the requests.
        Queue others = new Queue("test.assessment-events", true);
        admin.declareQueue(others);
        admin.declareBinding(BindingBuilder.bind(others).to(new TopicExchange(AssessmentMessaging.EXCHANGE, true, false))
                .with("#"));
        admin.purgeQueue(REQUESTS);
        admin.purgeQueue(WritingGradingCompletedMessagingConfig.DLQ);
    }

    @Test
    void eachEssayIsSentAloneAndTheTestIsCompletedWhenTheLastAnswerArrives() throws Exception {
        UUID attempt = startAttempt("TOPIC_TEST", task1(), task2());
        List<UUID> items = items(attempt);
        write(items.get(0), "The chart shows an increase.");
        write(items.get(1), "Some people agree.");
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attempt));

        Map<UUID, WritingGradingRequestedV1> requests = new HashMap<>();
        for (int i = 0; i < 2; i++) {
            WritingGradingRequestedV1 request = nextRequest();
            requests.put(request.data().subjectId(), request);
        }
        assertEquals(java.util.Set.copyOf(items), requests.keySet());
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                EssayGradingRequestedV1.EVENT_TYPE, attempt.toString()), "Learning is not asked as well");
        var first = requests.get(items.get(0));
        assertEquals("assessment", first.data().requester());
        assertEquals(attempt, first.data().groupId());
        assertEquals(userId, first.data().userId());
        assertTrue(first.data().countsAgainstDailyLimit());
        assertEquals("TASK_1", first.data().prompt().task());
        assertEquals("1990: 5%", first.data().prompt().chartFacts());
        assertEquals("The chart shows an increase.", first.data().essayText());

        answer(graded(first, "6.0"));
        await(() -> "COMPLETED".equals(aiStatus(items.get(0))));
        assertEquals("PROCESSING", aiStatus(items.get(1)));
        assertEquals(0, results(attempt), "one essay is still being graded");

        answer(graded(requests.get(items.get(1)), "4.0"));
        await(() -> results(attempt) == 1);
        assertEquals("A fair essay.", jdbc.queryForObject("SELECT llm_feedback->>'summary' FROM grading_jobs " +
                "WHERE idempotency_key = ?", String.class, "gate-essay:" + items.get(0) + ":ai"));
        JsonNode announced = json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type = ? " +
                "AND payload #>> '{data,attempt_id}' = ?", String.class, AssessmentCompletedV2.EVENT_TYPE,
                attempt.toString())).path("data").path("item_results");
        assertEquals(2, announced.size());
        announced.forEach(item -> assertTrue(item.path("essay_sent_to_ai").asBoolean()));
    }

    @Test
    void anAnswerDeliveredTwiceIsAppliedOnce() throws Exception {
        UUID attempt = submitted("TOPIC_TEST", "Submitted essay");
        WritingGradingCompletedV1 answer = failed(nextRequest(), "INVALID_GRADE");

        answer(answer);
        answer(answer);
        await(() -> "FAILED".equals(aiStatus(items(attempt).getFirst())));
        awaitAnswersTaken();

        assertEquals("LLM_FAILED", examinerReason(items(attempt).getFirst()));
        assertEquals(1, results(attempt));
        assertNull(broker.receive(WritingGradingCompletedMessagingConfig.DLQ));
    }

    @Test
    void anEssayPastTheDailyAllowanceGoesToAnExaminerWithTheQuotaReason() throws Exception {
        UUID attempt = submitted("PRACTICE_TEST", "Submitted essay");

        answer(failed(nextRequest(), "DAILY_LIMIT_REACHED"));
        await(() -> "FAILED".equals(aiStatus(items(attempt).getFirst())));

        assertEquals("LLM_QUOTA", examinerReason(items(attempt).getFirst()));
    }

    @Test
    void aSilentRequestIsSentAgainUnderTheSameIdAndALateAnswerIsStillTaken() throws Exception {
        UUID attempt = submitted("TOPIC_TEST", "Submitted essay");
        UUID item = items(attempt).getFirst();
        WritingGradingRequestedV1 first = nextRequest();

        jdbc.update("UPDATE grading_jobs SET processing_started_at = now() - interval '11 minutes' WHERE idempotency_key = ?",
                "gate-essay:" + item + ":ai");
        assertEquals(1, resend.run());
        assertEquals(first, nextRequest());

        answer(graded(first, "6.0"));
        await(() -> results(attempt) == 1);
        assertEquals("COMPLETED", aiStatus(item));
    }

    @Test
    void anEssayTooLongForTheGraderGoesStraightToAnExaminer() {
        UUID attempt = submitted("TOPIC_TEST", "a".repeat(WritingGradingRequestedV1.MAX_ESSAY_CHARS + 1));

        assertEquals("FAILED", aiStatus(items(attempt).getFirst()));
        assertEquals("LLM_FAILED", examinerReason(items(attempt).getFirst()));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                WritingGradingRequestedV1.EVENT_TYPE, attempt.toString()));
    }

    @Test
    void theAnswerForADeletedLearnerIsDropped() throws Exception {
        UUID attempt = submitted("TOPIC_TEST", "Submitted essay");
        WritingGradingRequestedV1 request = nextRequest();
        deletedUsers.recordDeletion(UUID.randomUUID(), userId, Instant.now());

        answer(graded(request, "6.0"));
        awaitAnswersTaken();

        assertEquals(0, results(attempt));
        assertNull(broker.receive(WritingGradingCompletedMessagingConfig.DLQ));
    }

    @Test
    void anAnswerThatBreaksTheContractIsParked() throws Exception {
        send("{\"event_type\":\"grading.writing-completed.v1\",\"data\":{\"status\":\"GRADED\"}}");

        assertNotNull(broker.receive(WritingGradingCompletedMessagingConfig.DLQ, WAIT.toMillis()));
    }

    private UUID submitted(String packageType, String essay) {
        UUID attempt = startAttempt(packageType, task2());
        write(items(attempt).getFirst(), essay);
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attempt));
        return attempt;
    }

    private void write(UUID item, String essay) {
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, item, "{}", Skill.WRITING, essay, null,
                "essay-" + item));
    }

    private static Map<String, Object> task1() {
        return Map.of("type", "ESSAY", "task", "TASK_1", "minWords", 150, "passBand", 5.5, "chartFacts", "1990: 5%");
    }

    private static Map<String, Object> task2() {
        return Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 5.5);
    }

    @SafeVarargs
    private UUID startAttempt(String packageType, Map<String, Object>... essays) {
        UUID version = UUID.randomUUID();
        List<Item> items = new ArrayList<>();
        for (Map<String, Object> spec : essays) {
            items.add(new Item(UUID.randomUUID(), items.size() + 1, "Discuss the topic", List.<Option>of(), spec,
                    "Model essay", BigDecimal.ONE, List.of(new KnowledgePointWeight(UUID.randomUUID(), BigDecimal.ONE))));
        }
        Section section = new Section(UUID.randomUUID(), "Writing", "WRITING", "Write an essay", 1, null, null, items);
        when(content.findPackageVersion(version)).thenReturn(Optional.of(new PackageVersion(version, UUID.randomUUID(),
                packageType, List.of(section))));
        return start.execute(new StartAssessmentAttemptCommand(userId, version, AttemptMode.STANDARD,
                AttemptChannel.WEB)).id();
    }

    private List<UUID> items(UUID attempt) {
        return jdbc.queryForList("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id = i.attempt_section_id " +
                "WHERE s.attempt_id = ? ORDER BY i.sort_order", UUID.class, attempt);
    }

    private WritingGradingRequestedV1 nextRequest() throws Exception {
        Message message = broker.receive(REQUESTS, WAIT.toMillis());
        assertNotNull(message, "no request reached grading-service");
        return json.readValue(message.getBody(), WritingGradingRequestedV1.class);
    }

    private WritingGradingCompletedV1 graded(WritingGradingRequestedV1 request, String band) {
        var criterion = new WritingGradeV1.Criterion("TR", new BigDecimal(band), List.of("Clear."), List.of(), null, null,
                null, null, null);
        return completed(request, "GRADED", null, new WritingGradeV1(List.of(criterion), List.of(), "A fair essay.",
                new BigDecimal(band), null, null, null, null, null, null, null, null, null, null, null));
    }

    private WritingGradingCompletedV1 failed(WritingGradingRequestedV1 request, String code) {
        return completed(request, "FAILED", code, null);
    }

    private WritingGradingCompletedV1 completed(WritingGradingRequestedV1 request, String status, String code,
                                                WritingGradeV1 grade) {
        var data = request.data();
        return new WritingGradingCompletedV1(UUID.randomUUID(), WritingGradingCompletedV1.EVENT_TYPE, Instant.now(),
                WritingGradingCompletedV1.SOURCE, new WritingGradingCompletedV1.Data(request.eventId(), data.requester(),
                data.subjectId(), data.groupId(), data.userId(), status, code, grade == null ? null : "WT2@1", grade));
    }

    private void answer(WritingGradingCompletedV1 answer) throws Exception {
        send(json.writeValueAsString(answer));
    }

    private void send(String body) {
        broker.send(GradingMessaging.EXCHANGE, GradingMessaging.writingCompletedRoutingKey("assessment"),
                MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8)).setContentType("application/json").build());
    }

    /** The answers are consumed in order by one consumer, so a parked marker means every earlier one was handled. */
    private void awaitAnswersTaken() {
        send("{}");
        Message marker = broker.receive(WritingGradingCompletedMessagingConfig.DLQ, WAIT.toMillis());
        assertNotNull(marker);
        assertEquals("{}", new String(marker.getBody(), StandardCharsets.UTF_8));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant end = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), "the condition was not met in time");
            Thread.sleep(50);
        }
    }

    private String aiStatus(UUID item) {
        return jdbc.queryForObject("SELECT status FROM grading_jobs WHERE idempotency_key = ?", String.class,
                "gate-essay:" + item + ":ai");
    }

    private String examinerReason(UUID item) {
        return jdbc.queryForObject("SELECT j.reason FROM test_examiner_reviews t JOIN grading_jobs j " +
                "ON j.human_review_submission_id = t.review_submission_id WHERE t.attempt_item_id = ?", String.class, item);
    }

    private int results(UUID attempt) {
        return count("SELECT count(*) FROM assessment_results WHERE attempt_id = ? AND status = 'COMPLETED'", attempt);
    }

    private int count(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count == null ? 0 : count;
    }
}
