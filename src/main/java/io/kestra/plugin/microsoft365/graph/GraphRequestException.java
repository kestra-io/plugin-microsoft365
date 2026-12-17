package io.kestra.plugin.microsoft365.graph;

import com.microsoft.graph.models.odataerrors.ODataError;
import com.microsoft.kiota.ApiException;
import lombok.Getter;

@Getter
public class GraphRequestException extends RuntimeException {
    private final int statusCode;

    GraphRequestException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    static GraphRequestException of(ApiException e, String action) {
        var status = e.getResponseStatusCode();
        var message = switch (status) {
            case 400 -> "Microsoft Graph rejected the request while trying to %s (HTTP 400). Check the path, query parameters and body."
                .formatted(action);
            case 401 -> "Authentication failed while trying to %s (HTTP 401). Check tenantId, clientId and the client secret or certificate."
                .formatted(action);
            case 403 -> "Permission denied while trying to %s (HTTP 403). Check that the app registration was granted the required Microsoft Graph application permission with admin consent."
                .formatted(action);
            case 404 -> "Not found while trying to %s (HTTP 404).".formatted(action);
            case 429 -> "Microsoft Graph kept throttling the request while trying to %s (HTTP 429), even after the automatic retries. Reduce the request rate or add a `retry` policy to the task."
                .formatted(action);
            case 503, 504 -> """
                Microsoft Graph was temporarily unavailable while trying to %s (HTTP %d). With the default `retryMode: THROTTLING_ONLY`, \
                HTTP 503 and 504 are only retried for GET requests: set `retryMode: TRANSIENT_ERRORS` to retry writes too, if the request \
                can safely run twice.""".formatted(action, status);
            default -> "Microsoft Graph error while trying to %s (HTTP %d).".formatted(action, status);
        };
        var detail = detail(e);
        if (detail != null) {
            message = "%s %s".formatted(message, detail);
        }
        return new GraphRequestException(message, status, e);
    }

    // Connection reset, timeout or unreadable error page (e.g. an HTML 502 from a proxy): Kiota throws a plain RuntimeException
    static GraphRequestException unreachable(RuntimeException e, String action) {
        return new GraphRequestException("Microsoft Graph could not be reached, or sent an unreadable response, while trying to %s: %s"
            .formatted(action, e.getMessage()), 0, e);
    }

    private static String detail(ApiException e) {
        if (e instanceof ODataError oDataError && oDataError.getError() != null) {
            var code = oDataError.getError().getCode();
            var msg = oDataError.getError().getMessage();
            return code != null ? "%s: %s".formatted(code, msg) : msg;
        }
        return e.getMessage();
    }
}
