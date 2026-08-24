package com.gateway.app.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.dto.WorkerClassifyResponse;
import com.gateway.app.resilience.DeadlineExceededException;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class WorkerProxyService {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;

    public WorkerProxyService(WebClient.Builder webClientBuilder, ObjectMapper objectMapper) {
        this.webClient = webClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    public Mono<WorkerClassifyResponse> classify(String baseUrl, List<String> texts) {
        return webClient
                .post()
                .uri(baseUrl + "/v1/classify")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("texts", texts))
                .retrieve()
                .onStatus(
                        HttpStatusCode::isError,
                        response ->
                                response.bodyToMono(String.class)
                                        .defaultIfEmpty("")
                                        .flatMap(
                                                body ->
                                                        Mono.error(
                                                                new WorkerUnavailableException(
                                                                        "worker returned "
                                                                                + response.statusCode()
                                                                                + ": "
                                                                                + body))))
                .bodyToMono(WorkerClassifyResponse.class)
                .onErrorMap(
                        error -> !(error instanceof WorkerUnavailableException),
                        error -> new WorkerUnavailableException("worker unreachable: " + error.getMessage()));
    }

    /**
     * Streams the worker's own SSE events back as parsed JSON, one element
     * per event (a token chunk or the terminal done event -- see
     * workers/slow-path/app/schemas.py). deadlineEpochMs is forwarded as
     * X-Deadline-Epoch-Ms so the worker can drop an already-expired request
     * instead of generating a response nobody is waiting for.
     *
     * exchangeToFlux (not retrieve()) is used deliberately: a 504 here means
     * the worker itself judged the deadline already passed (see
     * workers/slow-path/app/main.py) and carries its own small SSE error
     * body, which retrieve()'s default error handling would otherwise turn
     * into an opaque WebClientResponseException before we could read it.
     */
    public Flux<JsonNode> generate(
            String baseUrl, String prompt, int maxTokens, double temperature, long deadlineEpochMs) {
        return webClient
                .post()
                .uri(baseUrl + "/v1/generate")
                .header("X-Deadline-Epoch-Ms", String.valueOf(deadlineEpochMs))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt", prompt, "max_tokens", maxTokens, "temperature", temperature))
                .exchangeToFlux(
                        response -> {
                            if (response.statusCode().value() == 504) {
                                return Flux.error(
                                        new DeadlineExceededException("worker reported deadline exceeded"));
                            }
                            if (response.statusCode().isError()) {
                                return Flux.error(
                                        new WorkerUnavailableException(
                                                "worker returned " + response.statusCode()));
                            }
                            return response
                                    .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {})
                                    .map(this::parseSseData);
                        })
                .onErrorMap(
                        error ->
                                !(error instanceof WorkerUnavailableException)
                                        && !(error instanceof DeadlineExceededException),
                        error -> new WorkerUnavailableException("worker unreachable: " + error.getMessage()));
    }

    private JsonNode parseSseData(ServerSentEvent<String> sse) {
        try {
            return objectMapper.readTree(sse.data());
        } catch (Exception e) {
            throw new WorkerUnavailableException("malformed SSE payload from worker: " + e.getMessage());
        }
    }
}
