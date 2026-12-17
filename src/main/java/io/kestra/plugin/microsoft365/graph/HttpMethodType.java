package io.kestra.plugin.microsoft365.graph;

import com.microsoft.kiota.HttpMethod;

public enum HttpMethodType {
    GET,
    POST,
    PUT,
    PATCH,
    DELETE;

    HttpMethod toKiota() {
        return HttpMethod.valueOf(name());
    }
}
