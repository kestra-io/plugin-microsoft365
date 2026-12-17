package io.kestra.plugin.microsoft365.graph;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One request of a {@link Batch}, validated and with its url relative to the API version. */
record BatchItem(String id, String method, String url, Map<String, String> headers, Object body, List<String> dependsOn) {
    BatchItem withDependsOn(List<String> newDependsOn) {
        return new BatchItem(id, method, url, headers, body, newDependsOn);
    }

    Map<String, Object> toJson() {
        var json = new LinkedHashMap<String, Object>();
        json.put("id", id);
        json.put("method", method);
        json.put("url", url);
        if (!headers.isEmpty()) {
            json.put("headers", headers);
        }
        if (body != null) {
            json.put("body", body);
        }
        if (!dependsOn.isEmpty()) {
            json.put("dependsOn", dependsOn);
        }
        return json;
    }
}
