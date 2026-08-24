package com.gateway.app.adminapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class AdminAuthFilterTest {

    private AdminAuthFilter filter;

    @BeforeEach
    void setUp() {
        filter = new AdminAuthFilter(new AdminProperties("admin", "admin"));
    }

    @Test
    void nonAdminPathBypassesAuthEntirely() {
        ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/v1/predict").build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        StepVerifier.create(filter.filter(exchange, chainRecording(chainCalled))).verifyComplete();

        assertThat(chainCalled).isTrue();
    }

    @Test
    void correctCredentialsCallTheChain() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/admin/tenants")
                                .header(HttpHeaders.AUTHORIZATION, basic("admin", "admin"))
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        StepVerifier.create(filter.filter(exchange, chainRecording(chainCalled))).verifyComplete();

        assertThat(chainCalled).isTrue();
    }

    @Test
    void wrongPasswordRejectsWithoutCallingTheChain() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/admin/tenants")
                                .header(HttpHeaders.AUTHORIZATION, basic("admin", "wrong"))
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        StepVerifier.create(filter.filter(exchange, chainRecording(chainCalled))).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE))
                .isEqualTo("Basic realm=\"admin\"");
    }

    @Test
    void missingAuthorizationHeaderRejects() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(MockServerHttpRequest.get("/api/admin/tenants").build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        StepVerifier.create(filter.filter(exchange, chainRecording(chainCalled))).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void malformedBase64Rejects() {
        ServerWebExchange exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/admin/tenants")
                                .header(HttpHeaders.AUTHORIZATION, "Basic not-valid-base64!!!")
                                .build());
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        StepVerifier.create(filter.filter(exchange, chainRecording(chainCalled))).verifyComplete();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static WebFilterChain chainRecording(AtomicBoolean chainCalled) {
        return ex -> {
            chainCalled.set(true);
            return Mono.empty();
        };
    }

    private static String basic(String username, String password) {
        String raw = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
