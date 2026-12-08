package com.ieltspath.assessment.api.controller;

import com.ieltspath.events.messaging.DeadLetterReplayer;
import com.ieltspath.events.messaging.DeadLetterRoute;
import com.ieltspath.events.messaging.ReplayResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A replay can move points, plans and mails, so the log says who ran it, on which queue and how far it got. */
@ExtendWith(OutputCaptureExtension.class)
class DeadLetterReplayAuditLogTest {

    @Test
    void aReplayLogsTheAdministratorTheQueueAndTheCounts(CapturedOutput output) {
        String queue = "assessment.user-deleted.v1.dlq";
        DeadLetterReplayer replayer = mock(DeadLetterReplayer.class);
        when(replayer.routes()).thenReturn(List.of(DeadLetterRoute.toQueue(queue, "source")));
        when(replayer.replay(queue, 20)).thenReturn(new ReplayResult(queue, 3, 1));

        new DeadLetterAdminController(replayer).replay(queue, 20, new TestingAuthenticationToken("admin-id", null));

        assertThat(output).contains("adminId=admin-id deadLetterQueue=" + queue + " max=20 moved=3 remaining=1");
    }
}
