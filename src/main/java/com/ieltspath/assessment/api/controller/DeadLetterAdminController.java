package com.ieltspath.assessment.api.controller;

import com.ieltspath.events.messaging.DeadLetterCount;
import com.ieltspath.events.messaging.DeadLetterMessage;
import com.ieltspath.events.messaging.DeadLetterReplayer;
import com.ieltspath.events.messaging.InvalidDeadLetterBatchException;
import com.ieltspath.events.messaging.ReplayResult;
import com.ieltspath.events.messaging.UnknownDeadLetterQueueException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Lets an administrator see how many messages each dead-letter queue holds and send up to a set number back for another
 * try. Replay is for messages whose cause has been fixed; a message that fails again returns to its dead-letter queue.
 */
@RestController
@RequestMapping("/api/assessments/admin/dead-letters")
@PreAuthorize("hasRole('ADMIN')")
public class DeadLetterAdminController {
    private static final Logger log = LoggerFactory.getLogger(DeadLetterAdminController.class);

    private final DeadLetterReplayer replayer;

    public DeadLetterAdminController(DeadLetterReplayer replayer) {
        this.replayer = replayer;
    }

    @GetMapping
    public List<DeadLetterCount> counts() {
        return replayer.counts();
    }

    /** Metadata of the first messages, never their bodies, so an operator can tell why they are parked. */
    @GetMapping("/{deadLetterQueue}/messages")
    public List<DeadLetterMessage> messages(@PathVariable("deadLetterQueue") String deadLetterQueue,
                                            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return replayer.peek(deadLetterQueue, limit);
    }

    @PostMapping("/{deadLetterQueue}/replay")
    public ReplayResult replay(@PathVariable("deadLetterQueue") String deadLetterQueue,
                               @RequestParam(name = "max", defaultValue = "50") int max,
                               Authentication administrator) {
        if (replayer.routes().stream().noneMatch(route -> route.deadLetterQueue().equals(deadLetterQueue))) {
            throw new UnknownDeadLetterQueueException(deadLetterQueue);
        }
        if (max < 1 || max > DeadLetterReplayer.MAX_PER_CALL) {
            throw new InvalidDeadLetterBatchException(max);
        }
        ReplayResult result = replayer.replay(deadLetterQueue, max);
        log.info("Dead-letter replay: adminId={} deadLetterQueue={} max={} moved={} remaining={}",
                administrator.getName(), deadLetterQueue, max, result.moved(), result.remaining());
        return result;
    }
}
