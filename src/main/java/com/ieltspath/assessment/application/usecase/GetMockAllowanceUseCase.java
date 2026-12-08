package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.LearnerEntitlement;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * What the learner has left of the mock exam limit for the last 24 hours. Not transactional for the same reason as
 * {@link StartMockAttemptUseCase}: Access is read before a database connection is taken.
 */
@Service
public class GetMockAllowanceUseCase {
    private final LearnerEntitlement entitlement;
    private final MockAttemptCreator creator;

    public GetMockAllowanceUseCase(LearnerEntitlement entitlement, MockAttemptCreator creator) {
        this.entitlement = entitlement;
        this.creator = creator;
    }

    public MockAttemptCreator.Allowance execute(UUID userId) {
        return creator.allowance(userId, entitlement.premium());
    }
}
