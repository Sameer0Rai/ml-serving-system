package com.gateway.app.registry;

/** The registry points at a worker_pool name with no matching entry in gateway.worker-pools. */
public class WorkerPoolNotConfiguredException extends RuntimeException {
    public WorkerPoolNotConfiguredException(String workerPool) {
        super("worker pool '" + workerPool + "' has no configured base URL");
    }
}
