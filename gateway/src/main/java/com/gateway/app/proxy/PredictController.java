package com.gateway.app.proxy;

import com.gateway.app.auth.AuthenticatedTenant;
import com.gateway.app.cache.CacheKeyBuilder;
import com.gateway.app.cache.CachedPrediction;
import com.gateway.app.cache.PredictCacheService;
import com.gateway.app.dto.PredictRequest;
import com.gateway.app.dto.PredictResponse;
import com.gateway.app.dto.WorkerClassifyResponse;
import com.gateway.app.admission.AdmissionRejectedException;
import com.gateway.app.logging.MeteringService;
import com.gateway.app.registry.ModelNotFoundException;
import com.gateway.app.registry.ModelResolver;
import com.gateway.app.registry.ResolvedModel;
import com.gateway.app.registry.ShadowTrafficService;
import com.gateway.app.resilience.DeadlineExceededException;
import com.gateway.app.resilience.WorkerCallPipeline;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/v1")
public class PredictController {

    private final ModelResolver modelResolver;
    private final WorkerProxyService workerProxyService;
    private final PredictCacheService cacheService;
    private final MeteringService meteringService;
    private final WorkerCallPipeline pipeline;
    private final ShadowTrafficService shadowTrafficService;

    public PredictController(
            ModelResolver modelResolver,
            WorkerProxyService workerProxyService,
            PredictCacheService cacheService,
            MeteringService meteringService,
            WorkerCallPipeline pipeline,
            ShadowTrafficService shadowTrafficService) {
        this.modelResolver = modelResolver;
        this.workerProxyService = workerProxyService;
        this.cacheService = cacheService;
        this.meteringService = meteringService;
        this.pipeline = pipeline;
        this.shadowTrafficService = shadowTrafficService;
    }

    @PostMapping("/predict")
    public Mono<ResponseEntity<Object>> predict(
            @Valid @RequestBody PredictRequest request, ServerWebExchange exchange) {
        AuthenticatedTenant tenant =
                exchange.getAttribute(AuthenticatedTenant.EXCHANGE_ATTRIBUTE);
        long startNanos = System.nanoTime();

        return modelResolver
                .resolve(request.model(), tenant.tenantId())
                .doOnNext(resolved -> shadowTrafficService.mirror(resolved.shadows(), request.texts()))
                .flatMap(resolved -> resolveResponse(resolved, request, tenant, startNanos))
                .map(
                        response -> {
                            meteringService.logAsync(
                                    tenant,
                                    request.model(),
                                    response.modelVersion(),
                                    200,
                                    response.gatewayLatencyMs(),
                                    response.cacheHit(),
                                    null,
                                    false);
                            return ResponseEntity.ok().body((Object) response);
                        })
                .onErrorResume(
                        error -> {
                            HttpStatus status = statusFor(error);
                            double gatewayLatencyMs = elapsedMs(startNanos);
                            meteringService.logAsync(
                                    tenant,
                                    request.model(),
                                    null,
                                    status.value(),
                                    gatewayLatencyMs,
                                    false,
                                    error.getMessage(),
                                    false);
                            ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
                            if (error instanceof AdmissionRejectedException admissionRejected) {
                                builder.header(
                                        "Retry-After",
                                        String.valueOf(
                                                Math.max(1, (long) Math.ceil(admissionRejected.retryAfterSeconds()))));
                            }
                            return Mono.just(builder.body((Object) Map.of("error", error.getMessage())));
                        });
    }

    private Mono<PredictResponse> resolveResponse(
            ResolvedModel resolved, PredictRequest request, AuthenticatedTenant tenant, long startNanos) {
        String cacheKey = CacheKeyBuilder.build(resolved.alias(), request.texts());

        return cacheService
                .get(cacheKey)
                .<PredictResponse>map(cached -> fromCache(cached, startNanos))
                .switchIfEmpty(
                        pipeline.guard(
                                        resolved.workerPool(),
                                        tenant.tenantId(),
                                        tenant.tier(),
                                        () -> workerProxyService.classify(resolved.baseUrl(), request.texts()))
                                .map(
                                        workerResponse -> {
                                            cacheService.putAsync(
                                                    cacheKey,
                                                    new CachedPrediction(
                                                            resolved.alias(),
                                                            workerResponse.results(),
                                                            workerResponse.modelVersion()));
                                            return fromWorker(resolved, workerResponse, startNanos);
                                        }));
    }

    private PredictResponse fromCache(CachedPrediction cached, long startNanos) {
        return new PredictResponse(
                cached.resolvedAlias(),
                cached.results(),
                cached.workerModelVersion(),
                0.0,
                elapsedMs(startNanos),
                true);
    }

    private PredictResponse fromWorker(
            ResolvedModel resolved, WorkerClassifyResponse workerResponse, long startNanos) {
        return new PredictResponse(
                resolved.alias(),
                workerResponse.results(),
                workerResponse.modelVersion(),
                workerResponse.latencyMs(),
                elapsedMs(startNanos),
                false);
    }

    private HttpStatus statusFor(Throwable error) {
        if (error instanceof ModelNotFoundException) {
            return HttpStatus.NOT_FOUND;
        }
        if (error instanceof AdmissionRejectedException) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        if (error instanceof DeadlineExceededException) {
            return HttpStatus.GATEWAY_TIMEOUT;
        }
        if (error instanceof CallNotPermittedException) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (error instanceof WorkerUnavailableException) {
            return HttpStatus.BAD_GATEWAY;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private double elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }
}
