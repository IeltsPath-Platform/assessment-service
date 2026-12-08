package com.ieltspath.assessment.infrastructure.client;

import com.ieltspath.assessment.application.port.HumanGradingCreditPort;
import com.ieltspath.commonresilience.DownstreamRequestFactory;
import com.ieltspath.commonresilience.CallKind;
import com.ieltspath.commonresilience.DownstreamUnavailableException;
import com.ieltspath.commonresilience.ResilientCall;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import com.ieltspath.assessment.domain.exception.HumanGradingCreditConflictException;
import com.ieltspath.assessment.domain.exception.HumanGradingCreditInsufficientException;

import java.util.UUID;

@Component
public class AccessHumanGradingCreditClient implements HumanGradingCreditPort {
    private final RestClient client;
    private final ResilientCall resilientCall;
    private final AssessmentServiceTokenProvider serviceTokens;

    @Autowired
    public AccessHumanGradingCreditClient(RestClient.Builder builder,
            @Value("${assessment.access.base-url:http://localhost:8084}") String baseUrl, ResilientCall resilientCall,
            AssessmentServiceTokenProvider serviceTokens) {
        var factory = DownstreamRequestFactory.create();
        this.client = builder.requestFactory(factory).baseUrl(baseUrl).build();
        this.resilientCall = resilientCall;
        this.serviceTokens = serviceTokens;
    }

    AccessHumanGradingCreditClient(RestClient client) {
        this(client, ResilientCall.isolatedDefault());
    }

    AccessHumanGradingCreditClient(RestClient client, ResilientCall resilientCall) {
        this.client = client;
        this.resilientCall = resilientCall;
        this.serviceTokens = null;
    }

    @Override
    public boolean consume(UUID submissionId) {
        CreditResponse response = post("/consume", submissionId);
        return response != null && Boolean.TRUE.equals(response.charged());
    }

    @Override
    public void refund(UUID submissionId) {
        post("/refund", submissionId);
    }

    @Override
    public boolean consumeMock(UUID userId, UUID creditKey) {
        CreditResponse response = postMock("/consume", userId, creditKey);
        return response != null && Boolean.TRUE.equals(response.charged());
    }

    @Override
    public void closeMock(UUID userId, UUID creditKey) {
        postMock("/close", userId, creditKey);
    }

    private CreditResponse postMock(String path, UUID userId, UUID creditKey) {
        try {
            return resilientCall.call("access", CallKind.IDEMPOTENT_WRITE, () -> client.post()
                    .uri("/internal/access/mock-examiner-credits" + path)
                    .header(HttpHeaders.AUTHORIZATION, serviceTokens.authorizationHeader())
                    .header("X-Correlation-Id", GatewayRequestContext.correlationId())
                    .body(new MockCreditRequest(userId, creditKey)).retrieve().body(CreditResponse.class));
        } catch (DownstreamUnavailableException unavailable) {
            throw new RestClientException("Dịch vụ lượt chấm tạm thời không khả dụng.", unavailable);
        } catch (HttpClientErrorException exception) {
            if (exception.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) throw new HumanGradingCreditInsufficientException();
            if (exception.getStatusCode() == HttpStatus.CONFLICT) throw new HumanGradingCreditConflictException();
            throw exception;
        }
    }

    private CreditResponse post(String path, UUID submissionId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            throw new IllegalStateException("A learner bearer token is required for human grading credits");
        }
        try {
            return resilientCall.call("access", CallKind.IDEMPOTENT_WRITE, () -> client.post().uri("/internal/access/human-grading" + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.getToken().getTokenValue())
                    .body(new CreditRequest(submissionId)).retrieve().body(CreditResponse.class));
        } catch (DownstreamUnavailableException unavailable) {
            throw new RestClientException("Access Service is temporarily unavailable", unavailable);
        } catch (HttpClientErrorException exception) {
            if (exception.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) {
                throw new HumanGradingCreditInsufficientException();
            }
            if (exception.getStatusCode() == HttpStatus.CONFLICT) {
                throw new HumanGradingCreditConflictException();
            }
            throw exception;
        }
    }

    private record CreditRequest(UUID submissionId) {}
    private record MockCreditRequest(UUID userId, UUID creditKey) {}

    private record CreditResponse(UUID submissionId, Integer remainingCredits, Boolean charged) {}
}
