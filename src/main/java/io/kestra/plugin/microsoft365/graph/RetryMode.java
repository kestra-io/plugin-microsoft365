package io.kestra.plugin.microsoft365.graph;

import java.util.Set;

/**
 * Which failed responses are resent automatically.
 * <p>
 * HTTP 429 means that Microsoft Graph refused the request before running it, so it can always be resent. HTTP 503 and
 * 504 can be returned after the request was executed: resending a non-idempotent request (e.g. a {@code POST} that
 * creates a group or sends a message) may then run it twice. Reading twice is harmless, so a {@code GET} is always
 * resent on HTTP 503 and 504.
 */
public enum RetryMode {
    /** HTTP 429 is resent, and HTTP 503 and 504 only for {@code GET}: a write is never run twice. */
    THROTTLING_ONLY(Set.of(429)),
    /** HTTP 429, 503 and 504 are resent for every method: more resilient, but a write answered with 503 or 504 may run twice. */
    TRANSIENT_ERRORS(Set.of(429, 503, 504));

    private static final Set<Integer> TRANSIENT_STATUSES = Set.of(429, 503, 504);

    private final Set<Integer> statuses;

    RetryMode(Set<Integer> statuses) {
        this.statuses = statuses;
    }

    boolean retries(int status, String method) {
        return statuses.contains(status) || ("GET".equalsIgnoreCase(method) && TRANSIENT_STATUSES.contains(status));
    }
}
