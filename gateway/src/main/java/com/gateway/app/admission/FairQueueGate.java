package com.gateway.app.admission;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoSink;

/**
 * Weighted fair queueing across tenants competing for the same worker pool,
 * via Deficit Round Robin (DRR) adapted to unit-cost items (each request
 * costs exactly one "turn," unlike DRR's original variable-size-packet
 * setting). A per-pool concurrency cap gates how many admitted requests may
 * actually be dispatched (in flight against the worker) at once.
 *
 * DRR's deficit counter -- not plain weighted round robin -- matters here:
 * plain WRR would dispatch a tenant's full weight in one consecutive burst
 * per rotation, which under a scarce concurrency cap can let one tenant
 * monopolize every free slot for a while before the next tenant is even
 * considered. DRR instead grants each tenant its weight as "spending
 * power" every time its turn comes up, spends what it can against
 * available slots, and carries any unspent balance forward -- so a
 * low-weight tenant with a steady backlog still gets interleaved turns
 * instead of being starved behind a high-weight tenant's burst.
 */
@Service
public class FairQueueGate {

    private final FairQueueProperties properties;
    private final Map<String, PoolState> pools = new ConcurrentHashMap<>();

    public FairQueueGate(FairQueueProperties properties) {
        this.properties = properties;
    }

    /** Completes once this tenant has been granted a turn for workerPool. Cancel-safe. */
    public Mono<Void> acquire(String workerPool, Long tenantId, String tier) {
        PoolState pool =
                pools.computeIfAbsent(
                        workerPool, key -> new PoolState(properties.concurrencyFor(workerPool)));
        int weight = properties.weightForTier(tier);

        return Mono.create(
                sink -> {
                    pool.lock.lock();
                    try {
                        TenantState tenant =
                                pool.tenants.computeIfAbsent(tenantId, key -> new TenantState(weight));
                        tenant.weight = weight; // tier can change between requests; keep it current
                        boolean wasEmpty = tenant.waiters.isEmpty();
                        tenant.waiters.addLast(sink);
                        if (wasEmpty) {
                            pool.rotation.addLast(tenantId);
                        }
                        sink.onCancel(
                                () -> {
                                    pool.lock.lock();
                                    try {
                                        tenant.waiters.remove(sink);
                                    } finally {
                                        pool.lock.unlock();
                                    }
                                });
                    } finally {
                        pool.lock.unlock();
                    }
                    dispatch(pool);
                });
    }

    /** Frees the concurrency slot this tenant's most recent acquire() granted, and dispatches the next turn. */
    public void release(String workerPool, Long tenantId) {
        PoolState pool = pools.get(workerPool);
        if (pool == null) {
            return;
        }
        pool.lock.lock();
        try {
            pool.inFlight = Math.max(0, pool.inFlight - 1);
        } finally {
            pool.lock.unlock();
        }
        dispatch(pool);
    }

    private void dispatch(PoolState pool) {
        List<MonoSink<Void>> granted = new ArrayList<>();
        pool.lock.lock();
        try {
            while (pool.inFlight < pool.concurrency && !pool.rotation.isEmpty()) {
                Long tenantId = pool.rotation.peekFirst();
                TenantState tenant = pool.tenants.get(tenantId);
                if (tenant == null || tenant.waiters.isEmpty()) {
                    pool.rotation.pollFirst();
                    continue;
                }

                tenant.deficit += tenant.weight;
                boolean dispatchedAny = false;
                while (tenant.deficit >= 1 && !tenant.waiters.isEmpty() && pool.inFlight < pool.concurrency) {
                    MonoSink<Void> sink = tenant.waiters.pollFirst();
                    granted.add(sink);
                    tenant.deficit -= 1;
                    pool.inFlight++;
                    dispatchedAny = true;
                }

                pool.rotation.pollFirst();
                if (tenant.waiters.isEmpty()) {
                    tenant.deficit = 0; // genuinely idle -- no carryover
                } else {
                    pool.rotation.addLast(tenantId); // move to tail, deficit carries over
                }

                if (!dispatchedAny) {
                    // Ran out of concurrency slots before this tenant's
                    // deficit could be spent this round -- stop; resume on
                    // the next release().
                    break;
                }
            }
        } finally {
            pool.lock.unlock();
        }
        // Complete sinks only after releasing the lock -- a synchronous
        // continuation on sink.success() could otherwise re-enter acquire()/
        // release() on this thread while the lock is still held.
        for (MonoSink<Void> sink : granted) {
            sink.success();
        }
    }

    private static final class PoolState {
        final ReentrantLock lock = new ReentrantLock();
        final Deque<Long> rotation = new ArrayDeque<>();
        final Map<Long, TenantState> tenants = new LinkedHashMap<>();
        final int concurrency;
        int inFlight = 0;

        PoolState(int concurrency) {
            this.concurrency = concurrency;
        }
    }

    private static final class TenantState {
        final Deque<MonoSink<Void>> waiters = new ArrayDeque<>();
        int weight;
        int deficit = 0;

        TenantState(int weight) {
            this.weight = weight;
        }
    }
}
