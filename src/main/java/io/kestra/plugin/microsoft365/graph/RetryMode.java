package io.kestra.plugin.microsoft365.graph;

import java.util.Set;

// A 429 is refused before running so it is always resent, a 503 or 504 may come after the request ran so only reads are resent by default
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
