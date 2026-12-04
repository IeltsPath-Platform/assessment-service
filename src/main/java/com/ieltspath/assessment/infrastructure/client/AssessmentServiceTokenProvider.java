package com.ieltspath.assessment.infrastructure.client;

import com.ieltspath.commonsecurity.jwt.ServiceTokenIssuer;
import org.springframework.stereotype.Component;

/** Signs a short-lived least-privilege internal token for assessment's scheduled worker calls. */
@Component
public class AssessmentServiceTokenProvider {
    private static final String SERVICE = "assessment-service";

    private final ServiceTokenIssuer issuer;

    public AssessmentServiceTokenProvider(ServiceTokenIssuer issuer) {
        this.issuer = issuer;
    }

    public String authorizationHeader() {
        return issuer.authorizationHeader(SERVICE);
    }
}
