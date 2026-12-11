package com.ieltspath.assessment.infrastructure.client;

import com.ieltspath.commonobservability.CorrelationIdFilter;
import com.ieltspath.commonobservability.CorrelationRestClientCustomizer;
import com.ieltspath.commonresilience.ResilientCall;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestStaffDirectoryClientTest {
    private HttpServer server;
    private RestStaffDirectoryClient client;
    private final UUID user=UUID.randomUUID();
    private final List<String> correlations=new CopyOnWriteArrayList<>();
    private final List<String> authorizations=new CopyOnWriteArrayList<>();
    private final AtomicInteger calls=new AtomicInteger();
    private volatile boolean failFirst;
    private volatile String response;

    @BeforeEach void setup() throws Exception {
        MDC.remove(CorrelationIdFilter.MDC_KEY);
        response="{\"items\":[{\"userId\":\""+user+"\",\"displayName\":\"Tên nhân viên\",\"deleted\":false,\"revision\":2}]}";
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/users/staff-directory/v1/lookup",exchange->{
            correlations.add(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
            int status=failFirst && calls.incrementAndGet()==1 ? 503 : 200;
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        var builder=RestClient.builder();
        new CorrelationRestClientCustomizer().customize(builder);
        builder.requestInterceptor((request,body,execution)->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return execution.execute(request,body);
        });
        var tokens=mock(AssessmentServiceTokenProvider.class);
        when(tokens.authorizationHeader()).thenReturn("Bearer assessment-test-token");
        client=new RestStaffDirectoryClient(builder,ResilientCall.isolatedDefault(),tokens,
                "http://127.0.0.1:"+server.getAddress().getPort());
    }

    @AfterEach void cleanup() {
        MDC.remove(CorrelationIdFilter.MDC_KEY);
        if(server!=null) server.stop(0);
    }

    @Test void sharedCustomizerPreservesCallerContextAcrossResilientRetry() {
        failFirst=true;
        MDC.put(CorrelationIdFilter.MDC_KEY,"incoming-directory-context");
        var result=client.lookup(List.of(user));
        assertEquals("Tên nhân viên",result.getFirst().displayName());
        assertEquals(List.of("incoming-directory-context","incoming-directory-context"),correlations);
        assertEquals(List.of("Bearer assessment-test-token","Bearer assessment-test-token"),authorizations);
        assertEquals("incoming-directory-context",MDC.get(CorrelationIdFilter.MDC_KEY));
    }

    @Test void absentContextDoesNotInventACorrelationHeader() {
        client.lookup(List.of(user));
        assertEquals(1,correlations.size());
        assertNull(correlations.getFirst());
    }

    @Test void incompleteLookupIsRejectedInVietnamese() {
        response="{\"items\":[]}";
        var failure=assertThrows(IllegalStateException.class,()->client.lookup(List.of(user)));
        assertEquals("Dữ liệu tên nhân viên chưa đầy đủ.",failure.getMessage());
    }

    @Test void unrequestedIdentityIsRejected() {
        response=response.replace(user.toString(),UUID.randomUUID().toString());
        assertThrows(IllegalStateException.class,()->client.lookup(List.of(user)));
    }
}
