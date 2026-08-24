package com.gateway.app.admission;

public class AdmissionRejectedException extends RuntimeException {

    private final double retryAfterSeconds;

    public AdmissionRejectedException(String workerPool, double retryAfterSeconds) {
        super("worker pool '" + workerPool + "' is over capacity");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public double retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
