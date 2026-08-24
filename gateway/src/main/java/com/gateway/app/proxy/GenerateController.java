package com.gateway.app.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.app.admission.AdmissionRejectedException;
import com.gateway.app.auth.AuthenticatedTenant;
import com.gateway.app.dto.GenerateRequest;
import com.gateway.app.logging.MeteringService;
import com.gateway.app.registry.ModelNotFoundException;
import com.gateway.app.registry.ModelResolver;
import com.gateway.app.registry.ResolvedModel;
import com.gateway.app.resilience.DeadlineExceededException;
import com.gateway.app.resilience.WorkerCallPipeline;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

/**
 * POST /v1/generate -- SSE streaming, separate from /v1/predict because a
 * generation is a fundamentally different request/response shape (a
 * sequence of tokens over time, not one batch result). Uses the same
 * admission control / fair queueing / deadline / retry / circuit breaker
 * pipeline as /v1/predict (see WorkerCallPipeline) but in its two-phase
 * form (Ticket acquired, then the actual call made against it). Resolution
 * gets A/B routing the same as /v1/predict (ModelResolver doesn't
 * distinguish the two), but never dispatches shadow traffic -- see
 * ShadowTrafficService's Javadoc for why that's classification-only.
 *
 * Always returns HTTP 200 with a text/event-stream body -- including for
 * admission rejection, model-not-found, deadline-exceeded, and worker
 * failures, which are all surfaced as an in-band {"error": "..."} SSE
 * event instead of a distinct HTTP status. This endpoint originally
 * returned Mono&lt;ResponseEntity&lt;Flux&lt;ServerSentEvent&lt;String&gt;&gt;&gt;&gt; so
 * pre-stream failures could carry a real 404/429/504 status; that shape
 * turned out to produce a genuinely broken wire response under WebFlux +
 * Reactor Netty -- the chunked-encoding terminator was never written
 * before the connection closed, which curl tolerated (falling back to
 * treating connection-close as end-of-body) but any strict HTTP/1.1
 * client (Python's requests/urllib3, k6) rejected as "response ended
 * prematurely". Returning the Flux directly instead of wrapping it in
 * ResponseEntity uses WebFlux's dedicated SSE writer path and produces a
 * correctly terminated response. See choices.md for the full diagnosis
 * (confirmed via a raw-socket capture of the wire bytes) and the
 * always-200-with-in-band-errors tradeoff this implies.
 */
@RestController
@RequestMapping("/v1")
public class GenerateController {

    private static final String DEGRADED_MESSAGE =
            "The generation service is temporarily overloaded. Please retry shortly.";

    private final ModelResolver modelResolver;
    private final WorkerProxyService workerProxyService;
    private final WorkerCallPipeline pipeline;
    private final MeteringService meteringService;
    private final ObjectMapper objectMapper;

    public GenerateController(
            ModelResolver modelResolver,
            WorkerProxyService workerProxyService,
            WorkerCallPipeline pipeline,
            MeteringService meteringService,
            ObjectMapper objectMapper) {
        this.modelResolver = modelResolver;
        this.workerProxyService = workerProxyService;
        this.pipeline = pipeline;
        this.meteringService = meteringService;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/generate", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> generate(
            @RequestBody GenerateRequest request, ServerWebExchange exchange) {
        AuthenticatedTenant tenant = exchange.getAttribute(AuthenticatedTenant.EXCHANGE_ATTRIBUTE);
        long startNanos = System.nanoTime();

        return modelResolver
                .resolve(request.model(), tenant.tenantId())
                .flatMapMany(
                        resolved ->
                                pipeline.admitAndAcquire(resolved.workerPool(), tenant.tenantId(), tenant.tier())
                                        .flatMapMany(
                                                ticket -> streamFor(ticket, resolved, tenant, request, startNanos)))
                .onErrorResume(
                        error -> {
                            meteringService.logAsync(
                                    tenant,
                                    request.model(),
                                    null,
                                    200,
                                    elapsedMs(startNanos),
                                    false,
                                    error.getMessage(),
                                    false);
                            return Flux.just(sseFor(Map.of("error", errorMessageFor(error))));
                        });
    }

    private Flux<ServerSentEvent<String>> streamFor(
            WorkerCallPipeline.Ticket ticket,
            ResolvedModel resolved,
            AuthenticatedTenant tenant,
            GenerateRequest request,
            long startNanos) {
        AtomicBoolean degraded = new AtomicBoolean(false);
        AtomicReference<String> errorMessage = new AtomicReference<>();

        return pipeline
                .protectStream(
                        ticket,
                        () ->
                                workerProxyService.generate(
                                        resolved.baseUrl(),
                                        request.prompt(),
                                        request.maxTokensOrDefault(),
                                        request.temperatureOrDefault(),
                                        ticket.deadlineEpochMs()))
                .map(this::toClientEvent)
                .onErrorResume(
                        CallNotPermittedException.class,
                        ex -> {
                            degraded.set(true);
                            return degradedStream();
                        })
                .onErrorResume(
                        error -> {
                            errorMessage.set(errorMessageFor(error));
                            return Flux.just(sseFor(Map.of("error", errorMessage.get())));
                        })
                .doFinally(
                        signal -> {
                            ticket.release();
                            meteringService.logAsync(
                                    tenant,
                                    request.model(),
                                    resolved.alias(),
                                    200,
                                    elapsedMs(startNanos),
                                    false,
                                    errorMessage.get(),
                                    degraded.get());
                        });
    }

    /**
     * Graceful degradation (option (a) from docs/PLAN.md): when the
     * slow-path circuit breaker is open, return 200 with a canned,
     * deterministic body and degraded=true instead of an error event. With
     * only one LLM planned, routing to fast-path isn't a real substitute
     * (different task shape -- classification, not generation) and standing
     * up a second, smaller LLM purely as a fallback target is more
     * machinery than a saturated-pool response needs. See choices.md.
     */
    private Flux<ServerSentEvent<String>> degradedStream() {
        return Flux.just(
                sseFor(Map.of("token", DEGRADED_MESSAGE, "index", 0)),
                sseFor(
                        Map.of(
                                "done", true,
                                "model_version", "degraded-fallback",
                                "latency_ms", 0.0,
                                "tokens_generated", 0,
                                "degraded", true)));
    }

    private ServerSentEvent<String> toClientEvent(JsonNode node) {
        return sseFor(node);
    }

    private ServerSentEvent<String> sseFor(Object payload) {
        try {
            return ServerSentEvent.builder(objectMapper.writeValueAsString(payload)).build();
        } catch (Exception e) {
            return ServerSentEvent.builder("{\"error\":\"serialization failure\"}").build();
        }
    }

    private String errorMessageFor(Throwable error) {
        if (error instanceof ModelNotFoundException) {
            return error.getMessage();
        }
        if (error instanceof AdmissionRejectedException admissionRejected) {
            return admissionRejected.getMessage()
                    + " (retry after ~"
                    + Math.max(1, (long) Math.ceil(admissionRejected.retryAfterSeconds()))
                    + "s)";
        }
        if (error instanceof DeadlineExceededException) {
            return "deadline exceeded";
        }
        return error.getMessage();
    }

    private double elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }
}
