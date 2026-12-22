package io.kestra.plugin.microsoft365;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.kiota.ApiException;
import com.microsoft.kiota.ResponseHeaders;
import okhttp3.Response;

import java.io.IOException;

/** A non-2xx Graph response. The message is the one Graph sent, when it sent one. */
public class GraphApiException extends ApiException {
    private final String code;

    private GraphApiException(String message, String code) {
        super(message);
        this.code = code;
    }

    /** The Graph error code, or {@code null}. */
    public String getCode() {
        return code;
    }

    static GraphApiException of(Response response, ObjectMapper mapper) {
        var status = response.code();
        byte[] body;
        try {
            body = response.body() == null ? new byte[0] : response.body().bytes();
        } catch (IOException e) {
            body = new byte[0];
        }

        JsonNode error = null;
        try {
            error = body.length == 0 ? null : mapper.readTree(body).path("error");
        } catch (IOException e) {
            // not JSON, such as the HTML page of a gateway
        }

        String code = null;
        String message = null;
        if (error != null && error.isObject()) {
            code = error.path("code").textValue();
            message = error.path("message").textValue();
        }
        if (message == null) {
            message = body.length == 0
                ? "service returned status code" + status + " but no response body was found"
                : "service returned status code " + status + " without a Microsoft Graph error body";
        }

        var exception = new GraphApiException(message, code);
        exception.setResponseStatusCode(status);
        var headers = new ResponseHeaders();
        response.headers().names().forEach(name -> response.headers(name).forEach(value -> headers.add(name, value)));
        exception.setResponseHeaders(headers);
        return exception;
    }
}
