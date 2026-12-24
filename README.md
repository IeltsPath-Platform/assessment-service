# Assessment Service

Assessment Service owns assessment attempts and their local assessment history. It is a Spring MVC downstream service on port `8083` and uses the shared internal JWT security configuration.

## Scope

The service currently supports:

- creating attempts from a published Content package version, reading, submitting, expiring, and saving responses;
- grading objective (`CHOICE`/`FILL`) attempts automatically at submit, and essays and recorded Speaking
  answers with the AI of grading-service;
- the learner result view and the human grading flow for everything else;
- creating learner submissions and local grading job state;
- creating video practice attempts.

### Grading a placement attempt

A `PLACEMENT` attempt is graded automatically when submitted. Listening and Reading use their answer specs and convert
correct answers scaled to 40 questions to the existing IELTS bands. Writing uses graded submitted essays, with Task 2
weighted twice as much as Task 1. An essay never submitted contributes 0; a submitted essay with no grade is omitted,
and the result is marked partial. With `assessment.placement.speaking-grading.enabled` the recorded Speaking answers are
graded together by the AI of grading-service and the result waits for that grade, at most ten minutes; an AI failure goes
to an examiner. Without it Speaking is omitted unless `assessment.placement.speaking-band` is configured; its default is
unset. The overall band averages available skills, rounds to the nearest half band and is capped by the pool:
`BAND_0_3` at 3.0, `BAND_3_5` at 5.0, and `BAND_5_9` at 9.0. The completed result carries `pool`, `ceiling`,
`reachedCeiling` and `partial`; see [placement-retake-v1](../../docs/contracts/placement-retake-v1.md).

Assessment permits three started placement attempts in a rolling 24-hour window, independently of Learning's assignment
quota. A fourth start returns HTTP 429 `PLACEMENT_LIMIT_REACHED`. The learner may cancel an owned in-progress placement
attempt with `POST /api/assessments/attempts/{id}/cancel`; cancellation does not refund a started-attempt slot.
### Starting an attempt

The client sends only `{packageVersionId, mode, channel}`. Before opening a transaction, the service reads Content
Service `GET /internal/learning-content/package-versions/{id}`, forwarding the caller's gateway JWT and
`X-Correlation-Id` (unknown version → `404`, Content failure → `503 CONTENT_UNAVAILABLE`). `AttemptCreator` then writes,
in one transaction:

- the attempt type derived from the package type (`TOPIC_TEST`→`TOPIC_GATE`, `COURSE_TEST`→`COURSE_GATE`,
  `MOCK_TEST`→`MOCK`,
  `PLACEMENT_TEST`→`PLACEMENT`; `PRACTICE_SET` and `LESSON` → `422 PACKAGE_NOT_ATTEMPTABLE`);
- Reading `section_snapshot` `{title, skill, instructions, passage?}`; an audio section instead stores
  `{title, skill, instructions, audio:{url,durationSeconds}, solution:{transcript}}`, using Content's resolved `mediaUrl`;
- `question_snapshot` `{stem, options}` (no answer);
- `answer_snapshot` `{answerSpec, explanation, maxScore}`, which never reaches the learner before a passing result;
- the knowledge-point mapping (`attempt_item_knowledge_points` and `knowledge_snapshot`).

None of it is re-read from Content later. No learning goal is looked up; `learning_goal_id` stays null on new attempts.

### Deadline (`expiresAt`)

Only a `PRACTICE_TEST` attempt started with `mode = TIMED` has a deadline: `expiresAt` is the start time plus the sum of
the `time_limit_seconds` of the selected sections, and every one of those sections must have a limit (otherwise the
start fails with `PackageNotAttemptableException`). `PLACEMENT`, `TOPIC_GATE` and `COURSE_GATE` attempts
start with `expiresAt = null` whatever the mode, so they never expire and always accept answers and a submit. A `MOCK`
attempt has no overall `expiresAt` either: each skill has its own server-owned deadline (see "Mock exams" below).

The server enforces the deadline, on saving a response and on submit. A practice test gets a 30 second grace after
`expiresAt` (`AssessmentAttempt.PRACTICE_GRACE`) for the client that submits at the deadline; past it, saving a response
returns `409 ATTEMPT_EXPIRED` and a submit commits `EXPIRED` and returns `409 ATTEMPT_EXPIRED`. The client clock is only
a display: it must not be trusted to stop a late submit. An attempt of another type that somehow has an `expiresAt`
follows the same rule without the grace.

The learner structure maps each section snapshot to an allowlist object `{title, skill, instructions, passage?,
audio?:{url,durationSeconds}}`; it never returns `solution` or `transcript`. An older JSON snapshot missing `skill`
defaults to `READING`; an unparseable snapshot produces null fields. The latest completed learner result adds
`sectionSolutions:[{attemptSectionId,transcript}]` alongside the unchanged item `solutions` only when `percent ≥ 70`.
Both keys are absent below 70; a passing result without section transcripts has `sectionSolutions:[]`.
`AssessmentCompleted.v2` carries no transcript.

### Mock exams

A mock exam is the full test (Listening, Reading, Writing, Speaking, in that order) started by Learning after it takes
the fee: `POST /internal/assessments/mock-attempts` (idempotent by `requestId`), with
`GET /internal/assessments/mock-attempts/eligibility` checked first. Each skill has a deadline the server owns, set when
the previous skill ends; completing any part of a skill completes the skill, and a skill that ended cannot be reopened,
answered or sent an essay or recording. Reads lock a skill whose time ran out (after `assessment.mock.grace-seconds`) and
`MockExamDeadlineScheduler` closes exams nobody is reading. When the last skill ends, `MockExamAiGrading` sends the handed-in essays
(or saved drafts) and the recordings to the AI graders; the result is the placement report shape at
`GET /api/assessments/attempts/{id}/mock-result`. A skill that could not be graded leaves a `partial` result: Learning
refunds the fee and the attempt stops counting toward the 24-hour limit (Free 1, Premium 3), which
`GET /api/assessments/mock-exams/allowance` reports. A learner may then have an examiner grade Writing or Speaking again
(`/api/assessments/attempts/{id}/mock-examiner`, Premium credits as for any review); the examiner's band is written as
the next result version. V43 persists examiner request generations/work keys before consuming credits; pending creation
and refunds are recovered every `assessment.mock.examiner-recovery-ms` (30000 ms, up to 100 intents). Access V23 terminal
close prevents a stale worker spending a compensated key. `refundPending` stays true until compensation is confirmed;
deploy Access before Assessment. Full rules, errors and settings: [mock-exam-v1](../../docs/contracts/mock-exam-v1.md).

### Grading

- **Objective automatic:** when every item's answer spec is gradable (answer spec v1, `docs/contracts/answer-spec-v1.md`), submit
  writes result version 1 `COMPLETED`, one `item_results` row per item (correct = `maxScore`, wrong or omitted = 0) and
  the outbox row, all in the submit transaction. A repeated submit changes nothing.
- **Topic/course gate essays:** a submitted essay is queued for free background AI grading after the attempt is
  submitted. Essay answers use the `passBand` captured in the answer snapshot; an omitted essay scores zero. The result
  and `AssessmentCompleted.v2` outbox row are written after all submitted essays finish grading. Essays go to
  grading-service, one `grading.writing-requested.v1` request each, and `WritingGradingCompletedListener` applies each
  answer once. A grading that failed, a reached daily quota, or an essay the grader cannot use creates a queued
  human-review job. `MOCK` Writing and
  Speaking are graded by AI when the exam ends (see "Mock exams").
- **Speaking of a placement test or a mock exam:** all recordings of an attempt go to grading-service in one
  `grading.speaking-requested.v1` request, and `SpeakingGradeCompletedListener` keeps the first answer. No answer
  by the deadline counts as a grading that failed (TIMEOUT).
- **Human:** other ungradable items are left for graders to complete through the endpoints below.
- Submitting after the deadline (see "Deadline" above) commits `EXPIRED` and returns `409 ATTEMPT_EXPIRED`.

Both paths complete the result through `AssessmentResultCompleter`, which moves it to COMPLETED and writes
`AssessmentCompleted.v2` (with `package_version_id`, `learning_goal_id: null`) to `outbox_events` in the same
transaction. `OutboxRelay` publishes committed rows to the RabbitMQ exchange `assessment.events` with routing key
`assessment.completed.v2`, using publisher confirms. See `docs/contracts/assessment-completed-v2.md`.

IDs such as package, question and video references stay local logical references. Point debit, entitlement checks and provider execution are still follow-up work.

## HTTP API

All assessment routes require an authenticated internal JWT. The authenticated subject is obtained from `CurrentUserProvider`; ownership is checked in the application layer.

Starting any supported package tagged with `requiredFeatureKey` requires active Premium, including topic, course and
placement tests. Assessment checks Access before the local creation transaction: no subscription returns `403`
(`details.code = PREMIUM_REQUIRED`), an unavailable lookup returns `503` (`ENTITLEMENT_UNAVAILABLE`), and neither
creates an attempt or content snapshot. Untagged packages do not need this check. Mock exams retain their separate
start and eligibility flow. Existing attempt reads and progress retain their ownership and snapshot rules.

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/assessments/attempts` | Create an attempt from a Content package version. An unfinished topic test, placement test (same package version, without taking another slot of the 24-hour limit), or practice run of the same parts and mode whose time has not run out, is returned instead |
| `GET` | `/api/assessments/attempts/placement/current` | Caller's newest `PLACEMENT` attempt in any status; `204` (no body) when they never started one |
| `GET` | `/api/assessments/attempts/{id}` | Read an owned attempt |
| `GET` | `/api/assessments/attempts/{id}/structure` | Read the owned attempt structure. A submitted practice run that no longer holds every question of its parts answers `422 ATTEMPT_NOT_REBUILDABLE` |
| `POST` | `/api/assessments/attempts/{id}/sections/{sectionId}/start` | Record when the learner first opens a section (`204`); repeating it is harmless |
| `POST` | `/api/assessments/attempts/{id}/sections/{sectionId}/complete` | Finish a section (`204`); its items then reject new responses. Repeating it is harmless |
| `GET` | `/api/assessments/attempts/{id}/responses` | Saved responses of an owned attempt with their `revision`, so a client can resume |
| `PUT` | `/api/assessments/attempts/{id}/items/{itemId}/response` | Save a response with an expected revision |
| `POST` | `/api/assessments/attempts/{id}/submit` | Submit an attempt; auto-grades objective attempts |
| `POST` | `/api/assessments/attempts/{id}/expire` | Expire an attempt |
| `GET` | `/api/assessments/attempts/{id}/result` | Learner view of the latest COMPLETED version: `score`, `maxScore`, `percent`, per-item `correct`; `solutions[]` only when `percent ≥ 70` |
| `GET` | `/api/assessments/attempts/{id}/placement-result` | Owned completed `PLACEMENT` attempt: `overallBand`, `completedAt`, `skills[]` of `{skill, band}` and the report `sections[]` in test order: `{skill, title, questions[], essays[]}`. Listening/Reading questions carry `{number, prompt, learnerAnswer, correctAnswer, correct, explanation}`; Writing essays `{task, band, submitted, feedback}` where `feedback` is the LLM's `{summary, criteria[{code, band, comment}], focus[]}` or null |
| `POST` | `/api/assessments/submissions` | Create a Writing or Speaking submission. Placement takes it only while the attempt is in progress; placement and mock require the item's section skill. Recordings are uploaded first as WAV (`/api/assessments/speaking-recordings`) |
| `POST` | `/api/assessments/grading-jobs` | Create local grading job state |
| `GET` | `/api/assessments/grading-jobs/{id}` | Read an owned grading job |
| `POST` | `/api/assessments/video-practice` | Create a video practice attempt |

### Grader endpoints

`EXAMINER` and `ADMIN` complete a result version over HTTP. Every other role gets `403`.

| Method | Path | Body | Response |
|---|---|---|---|
| `POST` | `/api/assessments/grading/attempts/{attemptId}/results` | `{overallBand?}` (optional body) | `201` + result; opens the next DRAFT version |
| `PUT` | `/api/assessments/grading/results/{resultId}/details` | `overallBand`, `skillScores[]`, `itemResults[]`, `errors[]`, `knowledgeJudgments[]` | `204` |
| `POST` | `/api/assessments/grading/results/{resultId}/finalize` | — | `200` + result; emits `AssessmentCompleted.v2` |

- Opening a version fails with `400` while the latest version is still DRAFT/PROCESSING or the attempt is not submitted.
- Details apply only to the latest version while it is still being graded, with the same checks as the learner
  flow: items belong to the attempt, `score ≤ maxScore`, judgments only for knowledge points snapshotted on the item.
  Each item result needs `score` and `maxScore`; an omitted `feedbackSnapshot` is stored as `{}`.
- `overallBand` in the details always replaces the version's band, and omitting it clears the band, so a finalized
  result only ever carries the grader's band. Learners cannot open result versions.
- Finalize is idempotent: finalizing a COMPLETED result returns it and writes no second outbox row.
- Any EXAMINER can grade any result. There is no assignment model (`human_reviews`) yet.

### Reads for the Mentor and R&D screens

| Method | Path | Roles | Purpose |
|---|---|---|---|
| `GET` | `/api/assessments/qa-reviews/queue`, `/mine` | `EXAMINER` (Mentor) | QA review queue and the reviews the caller claimed |
| `GET` | `/api/assessments/admin/examiner-quality` | `ADMIN` | Quality per examiner, with the examiner's name |

Names come from user-service in batches of 50, with the caller's own bearer token; when user-service cannot answer, the
rows are returned without names. Shapes and errors: [assessment-grading-v1](../../docs/contracts/assessment-grading-v1.md).
Set `USER_SERVICE_URL` (config key `assessment.user.base-url`, default `http://localhost:8085`) when running outside Compose.

Validation and domain errors use the module's `ErrorResponse` handler. Response saves use optimistic revision checks and return a conflict when the expected revision is stale.

Unknown routes and missing static resources return `404`; malformed UUIDs, invalid parameters, malformed JSON and
unknown JSON enum values return `400`. Their `message` is Vietnamese, in the same error envelope as business errors.
Writing review completion requires exactly `taskResponse`, `coherence`, `lexical`, `grammar`, each once; see
[human-review-v1](../../docs/contracts/human-review-v1.md). Invalid criteria never finish the review or emit mastery evidence.

## Persistence and configuration

The service owns the `assessment_db` PostgreSQL database. Flyway migrations are under `src/main/resources/db/migration` and Hibernate runs with `ddl-auto=validate` through centralized configuration. Set these runtime variables when running against a local database:

- `ASSESSMENT_DB_URL`
- `ASSESSMENT_DB_USERNAME`
- `ASSESSMENT_DB_PASSWORD`
- `GATEWAY_INTERNAL_JWT_SECRET`
- `INTERNAL_JWT_ISSUER`
- `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`
- `CONTENT_SERVICE_URL`
- `ASSESSMENT_OUTBOX_RELAY_ENABLED` (default `true`)
- `ASSESSMENT_ESSAY_GRADING_STUCK_AFTER` (default `PT10M`) and `ASSESSMENT_ESSAY_GRADING_RESEND_LIMIT` (default `2`): how long a request without an answer waits, and how many times it is sent again before an examiner takes the essay.
- `ASSESSMENT_GRADING_SERVICE_WRITING_ENABLED` (default `true` in the config repository): grading-service grades the essays of every test and must run too; Learning keeps the detailed grade the learner reads. `false` sends the essays to Learning's own grader instead. Essays already sent get their answer from where they were sent. Assessment has no LLM settings.
- `ASSESSMENT_GRADING_SERVICE_SPEAKING_ENABLED` (default `true` in the config repository): the same for the recordings of placement tests and mock exams. `false` sends them to Learning, which then grades them itself. Requests already sent get their answer from where they were sent.

The service imports configuration from Config Server and registers with Eureka using the shared project runtime configuration. Do not put credentials or JWT secret values in source or documentation.

## Architecture

The module follows the project layering convention:

```text
api -> application -> domain
infrastructure -> domain
```

Controllers map validated HTTP requests to application commands. Use cases coordinate domain objects, repository contracts, and the `application/port` interfaces for Content snapshots and outbox publishing. Attempt creation does not call User Service or require a learning goal. JPA entities, Spring Data repositories, mappers, adapters, the HTTP client (`infrastructure/client`), and the outbox relay (`infrastructure/messaging`) stay in infrastructure.

## Verification

From the repository root:

```powershell
mvn -pl services/assessment-service -am test
mvn -pl services/assessment-service -am compile -DskipTests
```

The module includes application/domain tests, a grading controller slice test with method security enabled, a
Testcontainers outbox test (PostgreSQL and RabbitMQ, including the grader open → details → finalize → relay chain), and
a Testcontainers PostgreSQL schema test.
The schema test applies Flyway, validates JPA mappings with Hibernate, and checks assessment result and video-practice
persistence against the V5 schema; it is skipped when Docker is unavailable. Creating video practice requires `videoId`,
`segmentId`, `practiceType`, and `referenceTextSnapshot` so the attempt retains its segment and transcript snapshot.
