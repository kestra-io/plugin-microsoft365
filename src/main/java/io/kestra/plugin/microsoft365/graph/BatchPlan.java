package io.kestra.plugin.microsoft365.graph;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Validates the requests of a Batch, groups them by dependency, splits them into windows and batches, and picks the ones to resend
final class BatchPlan {
    static final int FAILED_DEPENDENCY = 424;

    private BatchPlan() {
    }

    /** A contiguous range of requests made of whole dependency groups. */
    record Window(List<BatchItem> items, List<List<BatchItem>> groups) {
    }

    // A window keeps the order of the requests and never ends inside a dependency group
    static List<Window> windows(List<BatchItem> items, List<List<BatchItem>> groups, int size) {
        var groupOf = new HashMap<String, List<BatchItem>>();
        groups.forEach(group -> group.forEach(item -> groupOf.put(item.id(), group)));
        var position = new HashMap<String, Integer>();
        for (var i = 0; i < items.size(); i++) {
            position.put(items.get(i).id(), i);
        }

        var windows = new ArrayList<Window>();
        var start = 0;
        var end = -1;
        for (var i = 0; i < items.size(); i++) {
            // the items of a group are in the order of the requests: its last item is the furthest one
            end = Math.max(end, position.get(groupOf.get(items.get(i).id()).getLast().id()));
            if (i == end && (i + 1 - start >= size || i == items.size() - 1)) {
                var windowItems = List.copyOf(items.subList(start, i + 1));
                var seen = Collections.newSetFromMap(new IdentityHashMap<List<BatchItem>, Boolean>());
                var windowGroups = new ArrayList<List<BatchItem>>();
                for (var item : windowItems) {
                    var group = groupOf.get(item.id());
                    if (seen.add(group)) {
                        windowGroups.add(group);
                    }
                }
                windows.add(new Window(windowItems, windowGroups));
                start = i + 1;
            }
        }
        return windows;
    }

    // Requests retried by the retry mode and 424s, provided each of their dependencies is resent too or succeeded
    static Set<String> toResend(List<BatchItem> group, Map<String, Map<String, Object>> responses, RetryMode retryMode) {
        var resend = new HashSet<String>();
        for (var item : group) {
            var status = status(responses.get(item.id()));
            if (retryMode.retries(status, item.method()) || status == FAILED_DEPENDENCY) {
                resend.add(item.id());
            }
        }
        // a chain of dependents (a <- b <- c) is resolved one level per pass
        var changed = true;
        while (changed) {
            changed = false;
            for (var item : group) {
                if (!resend.contains(item.id())) {
                    continue;
                }
                var dependencies = item.dependsOn();
                var dependencyFailed = dependencies.stream().anyMatch(d -> !resend.contains(d) && !isSuccess(status(responses.get(d))));
                // a 424 is only worth resending along with the request it depends on
                var orphan424 = status(responses.get(item.id())) == FAILED_DEPENDENCY && dependencies.stream().noneMatch(resend::contains);
                if (dependencyFailed || orphan424) {
                    resend.remove(item.id());
                    changed = true;
                }
            }
        }
        return resend;
    }

    static List<BatchItem> toItems(GraphApiClient api, ApiVersion version, List<Map<String, Object>> requests) {
        var items = new ArrayList<BatchItem>(requests.size());
        var ids = new HashSet<String>();
        for (var i = 0; i < requests.size(); i++) {
            items.add(toItem(api, version, requests.get(i), i + 1, ids));
        }
        checkDependencies(items, ids);
        return items;
    }

    private static BatchItem toItem(GraphApiClient api, ApiVersion version, Map<String, Object> request, int position, Set<String> ids) {
        var url = request.get("url");
        if (url == null || String.valueOf(url).isBlank()) {
            throw new IllegalArgumentException("Request #%d has no `url`".formatted(position));
        }
        var id = request.get("id") != null ? String.valueOf(request.get("id")) : String.valueOf(position);
        if (!ids.add(id)) {
            throw new IllegalArgumentException("Duplicate request id '%s': ids must be unique".formatted(id));
        }
        var method = request.get("method") != null ? String.valueOf(request.get("method")).toUpperCase() : "GET";
        try {
            HttpMethodType.valueOf(method);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Request '%s' has an unsupported method '%s': use GET, POST, PUT, PATCH or DELETE".formatted(id, method));
        }

        var headers = new LinkedHashMap<String, String>();
        if (request.get("headers") instanceof Map<?, ?> h) {
            h.forEach((k, v) -> headers.put(String.valueOf(k), String.valueOf(v)));
        }
        var hasContentType = headers.keySet().stream().anyMatch("content-type"::equalsIgnoreCase);
        var body = request.get("body");
        if (body instanceof String s && !s.isBlank()) {
            // a JSON string body is sent as a JSON value, not as an escaped string
            var json = GraphApiClient.parseJson(s.getBytes(StandardCharsets.UTF_8));
            if (json.isPresent()) {
                body = json.get();
            } else if (!hasContentType) {
                throw new IllegalArgumentException("""
                    Request '%s' has a `body` string that is not valid JSON: give a JSON object, or a base64-encoded body \
                    with its `Content-Type` header, as Microsoft Graph requires for non-JSON bodies inside a batch""".formatted(id));
            }
        }
        if (body != null && !hasContentType) {
            headers.put("Content-Type", "application/json");
        }

        var dependsOn = new ArrayList<String>();
        if (request.get("dependsOn") instanceof List<?> deps) {
            deps.forEach(d -> dependsOn.add(String.valueOf(d)));
        } else if (request.get("dependsOn") != null) {
            dependsOn.add(String.valueOf(request.get("dependsOn")));
        }

        return new BatchItem(id, method, api.batchRelativeUrl(version, String.valueOf(url)), headers, body, dependsOn);
    }

    private static void checkDependencies(List<BatchItem> items, Set<String> ids) {
        for (var item : items) {
            for (var dependency : item.dependsOn()) {
                if (!ids.contains(dependency)) {
                    throw new IllegalArgumentException("Request '%s' depends on unknown request '%s'".formatted(item.id(), dependency));
                }
            }
        }
    }

    static List<List<BatchItem>> dependencyGroups(List<BatchItem> items, int batchSize) {
        var parent = new HashMap<String, String>();
        items.forEach(item -> parent.put(item.id(), item.id()));
        for (var item : items) {
            for (var dependency : item.dependsOn()) {
                union(parent, item.id(), dependency);
            }
        }

        var groups = new LinkedHashMap<String, List<BatchItem>>();
        for (var item : items) {
            groups.computeIfAbsent(find(parent, item.id()), k -> new ArrayList<>()).add(item);
        }
        for (var group : groups.values()) {
            if (group.size() > batchSize) {
                throw new IllegalArgumentException("%d requests are linked by `dependsOn` (starting with '%s'), but a batch holds at most %d requests"
                    .formatted(group.size(), group.getFirst().id(), batchSize));
            }
        }
        return new ArrayList<>(groups.values());
    }

    // Graph does not support a batch mixing unrelated dependency chains: a dependency group gets its own batch
    static List<List<BatchItem>> pack(List<List<BatchItem>> groups, int batchSize) {
        var chunks = new ArrayList<List<BatchItem>>();
        var current = new ArrayList<BatchItem>();
        for (var group : groups) {
            if (group.size() > 1) {
                chunks.add(List.copyOf(group));
                continue;
            }
            if (current.size() + group.size() > batchSize) {
                chunks.add(current);
                current = new ArrayList<>();
            }
            current.addAll(group);
        }
        if (!current.isEmpty()) {
            chunks.add(current);
        }
        return chunks;
    }

    // toResend only keeps the dependencies that are resent or succeeded, so the others can be dropped
    static List<BatchItem> withoutSucceededDependencies(List<BatchItem> group) {
        var ids = new HashSet<String>();
        group.forEach(item -> ids.add(item.id()));
        return group.stream()
            .map(item -> item.withDependsOn(item.dependsOn().stream().filter(ids::contains).toList()))
            .toList();
    }

    static boolean isSuccess(int status) {
        return status >= 200 && status < 400;
    }

    static int status(Map<String, Object> response) {
        if (response == null) {
            return 0;
        }
        return response.get("status") instanceof Number n ? n.intValue() : 0;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        var rootA = find(parent, a);
        var rootB = find(parent, b);
        if (!rootA.equals(rootB)) {
            parent.put(rootB, rootA);
        }
    }

    private static String find(Map<String, String> parent, String id) {
        var current = id;
        while (!parent.get(current).equals(current)) {
            current = parent.get(current);
        }
        return current;
    }
}
