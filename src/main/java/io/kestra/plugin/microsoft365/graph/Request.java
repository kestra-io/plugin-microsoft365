package io.kestra.plugin.microsoft365.graph;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Metric;
import io.kestra.core.models.executions.metrics.Counter;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.File;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Call any Microsoft Graph API endpoint",
    description = """
        Sends a request to any Microsoft Graph endpoint (v1.0 or beta) and returns the response.

        Authentication is handled by the task: the access token is acquired from the app registration credentials,
        cached and renewed automatically, so a long pagination never fails on an expired token. Throttled requests
        (HTTP 429), and unavailable reads (HTTP 503 and 504 on a `GET`), are retried automatically, honouring the
        `Retry-After` header. See `retryMode` to also retry writes on HTTP 503 and 504.

        Collection responses (a `value` array) are paginated automatically by following `@odata.nextLink` (always
        with `GET`) until `maxItems` items are collected. With `fetchType: STORE`, the items are streamed to an ION
        file page by page, so very large collections do not need to fit in memory. The `@odata.deltaLink` of a delta
        query is exposed as `deltaLink`, to be used as `path` by the next run.

        Responses that are not JSON (e.g. `/drives/{id}/items/{id}/content` or `/me/photo/$value`) are streamed as is
        to internal storage and exposed as `uri`. A response is read as JSON when its content starts with `{` or `[`
        and parses as JSON, so a JSON file downloaded this way is returned as an object, not as a file.

        The Microsoft Graph permissions required depend on the endpoint called, see the endpoint documentation.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List all the users of the tenant into an ION file",
            full = true,
            code = """
                id: graph_list_users
                namespace: company.team

                tasks:
                  - id: users
                    type: io.kestra.plugin.microsoft365.graph.Request
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    path: /users
                    queryParameters:
                      $select: id,displayName,mail,department
                      $top: "999"
                    fetchType: STORE

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.users.count }} users written to {{ outputs.users.uri }}"
                """
        ),
        @Example(
            title = "Advanced query on group members (ConsistencyLevel header and $count)",
            full = true,
            code = """
                id: graph_group_members
                namespace: company.team

                inputs:
                  - id: groupId
                    type: STRING

                tasks:
                  - id: members
                    type: io.kestra.plugin.microsoft365.graph.Request
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    path: "/groups/{{ inputs.groupId }}/members/microsoft.graph.user"
                    headers:
                      ConsistencyLevel: eventual
                    queryParameters:
                      $count: "true"
                      $filter: "accountEnabled eq true"
                      $select: id,userPrincipalName
                """
        ),
        @Example(
            title = "Update a user (PATCH with a JSON body)",
            full = true,
            code = """
                id: graph_update_user
                namespace: company.team

                inputs:
                  - id: userId
                    type: STRING

                tasks:
                  - id: update
                    type: io.kestra.plugin.microsoft365.graph.Request
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    method: PATCH
                    path: "/users/{{ inputs.userId }}"
                    body:
                      department: IT
                      jobTitle: Engineer
                    fetchType: NONE
                """
        )
    },
    metrics = {
        @Metric(name = "items", type = Counter.TYPE, unit = "items", description = "Number of collection items collected across all the pages")
    }
)
public class Request extends AbstractGraphApiTask implements RunnableTask<Request.Output> {

    @Schema(
        title = "HTTP method",
        description = "`GET` (default), `POST`, `PUT`, `PATCH` or `DELETE`."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<HttpMethodType> method = Property.ofValue(HttpMethodType.GET);

    @Schema(
        title = "Path of the Graph endpoint",
        description = """
            Relative to the API version, e.g. `/users`, `users/{id}/memberOf` or `/sites/root/lists`. Characters that
            are not valid in a URL, such as the `#` of guest user principal names (`#EXT#`) or spaces, are encoded.
            An absolute URL on the Graph host (e.g. an `@odata.nextLink` or `@odata.deltaLink` kept from a previous
            run) is used as is. Any other host is rejected, so that the access token is never sent outside of Graph.
            """
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> path;

    @Schema(
        title = "Query parameters",
        description = "OData query parameters such as `$select`, `$filter`, `$expand`, `$top`, `$orderby`, `$count` or `$search`. Values can be strings, numbers or booleans and are URL-encoded by the task."
    )
    @PluginProperty(group = "main")
    private Property<Map<String, Object>> queryParameters;

    @Schema(
        title = "HTTP headers",
        description = "Additional request headers, e.g. `ConsistencyLevel: eventual` for advanced directory queries or `Prefer`. The `Authorization` header is set by the task."
    )
    @PluginProperty(group = "advanced")
    private Property<Map<String, String>> headers;

    @Schema(
        title = "Request body",
        description = "Body of `POST`, `PUT` and `PATCH` requests, either as a YAML/JSON object or as a JSON string. Sent as `application/json` unless a `Content-Type` header is given."
    )
    @PluginProperty(group = "main")
    private Property<Object> body;

    @Schema(
        title = "Follow pagination",
        description = "For collection responses, follow `@odata.nextLink` until there are no more pages or `maxItems` is reached. Default `true`. When `false`, only the first page is returned and `nextLink` is set if more pages exist."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> fetchAllPages = Property.ofValue(true);

    @Schema(
        title = "Maximum number of items",
        description = "Stops the pagination once this number of collection items is collected. Must be at least `1`. No limit by default. When the limit falls in the middle of a page, the rest of that page is dropped and `nextLink` is not set, since resuming from it would skip those items."
    )
    @PluginProperty(group = "processing")
    private Property<@Min(1) Integer> maxItems;

    @Schema(
        title = "How to output the response",
        description = """
            FETCH - outputs the collection items (or the single object) as `rows`
            FETCH_ONE - outputs the first item (or the single object) as `row`
            STORE - stores the items in an ION file and outputs its `uri`, recommended for large collections
            NONE - only outputs `count`

            Default `FETCH`. Non-JSON responses are always stored and exposed as `uri`.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rMethod = runContext.render(method).as(HttpMethodType.class).orElse(HttpMethodType.GET);
        var rPath = runContext.render(path).as(String.class)
            .orElseThrow(() -> new IllegalArgumentException("path is required"));
        var rQuery = new LinkedHashMap<String, String>();
        runContext.render(queryParameters).asMap(String.class, Object.class)
            .forEach((k, v) -> rQuery.put(k, String.valueOf(v)));
        var rHeaders = runContext.render(headers).asMap(String.class, String.class);
        var rBody = GraphApiClient.toJsonBytes(renderBody(runContext));
        var rFetchAll = runContext.render(fetchAllPages).as(Boolean.class).orElse(true);
        // also checked at runtime: @Min/@Max on a Property are enforced from Kestra 2.x only, and never on a rendered expression
        var rMaxItems = runContext.render(maxItems).as(Integer.class).orElse(Integer.MAX_VALUE);
        if (rMaxItems < 1) {
            throw new IllegalArgumentException("`maxItems` must be greater than or equal to 1, got %d".formatted(rMaxItems));
        }
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rVersion = renderApiVersion(runContext);

        var api = graphApi(runContext);
        var url = api.url(rVersion, rPath, rQuery);
        var action = "%s %s".formatted(rMethod, rPath);
        runContext.logger().info("Microsoft Graph request: {} {}", rMethod, url);

        // streamed to a file: the response can be a large binary content (e.g. a file download)
        var responseFile = runContext.workingDir().createTempFile().toFile();
        var response = api.sendToFile(rMethod.toKiota(), url, rHeaders, rBody, action, responseFile);
        var output = read(runContext, api, response.size(), responseFile, rHeaders, rFetchAll, rMaxItems, rFetchType, rPath, action);
        return output.toBuilder().headers(response.headers()).build();
    }

    private Output read(RunContext runContext, GraphApiClient api, long size, File responseFile, Map<String, String> rHeaders, boolean rFetchAll,
                        int rMaxItems, FetchType rFetchType, String rPath, String action) throws Exception {
        if (size == 0) {
            return Output.builder().count(0).build();
        }
        var parsed = GraphApiClient.parseJsonFile(responseFile);
        if (parsed.isEmpty()) {
            runContext.logger().info("Microsoft Graph returned {} bytes of non-JSON content, stored in internal storage", size);
            return Output.builder().uri(putFile(runContext, responseFile)).count(1).build();
        }

        var first = parsed.get();
        if (!isCollection(first)) {
            return singleObject(runContext, first, rFetchType);
        }

        @SuppressWarnings("unchecked")
        var page = (Map<String, Object>) first;
        var context = stringValue(page.get("@odata.context"));
        Long totalCount = page.get("@odata.count") instanceof Number n ? n.longValue() : null;

        // a next link is always read with GET and without the body of the first request
        var pageHeaders = new LinkedHashMap<>(rHeaders);
        pageHeaders.keySet().removeIf("content-type"::equalsIgnoreCase);

        // FETCH_ONE only needs the first item: no need to read the next pages
        var collector = new Collector(runContext, rFetchType, rFetchType == FetchType.FETCH_ONE ? 1 : rMaxItems);
        try {
            String nextLink = collector.add(page);
            var pages = 1;
            while (rFetchAll && nextLink != null && !collector.isFull()) {
                pages++;
                var nextPage = GraphApiClient.nextPage(api, nextLink, pageHeaders, "%s (page %d)".formatted(action, pages));
                runContext.logger().debug("Fetched page {} of {}", pages, rPath);
                nextLink = collector.add(nextPage);
            }
            if (collector.truncated) {
                // resuming from these links would skip the rest of the truncated page
                if (nextLink != null || collector.deltaLink != null) {
                    runContext.logger().info("`maxItems` reached in the middle of page {}: `nextLink` and `deltaLink` are not set, since resuming from them would skip the rest of that page", pages);
                }
                nextLink = null;
                collector.deltaLink = null;
            }
            var uri = collector.finish();
            runContext.logger().info("Retrieved {} items from {} ({} page(s))", collector.count, rPath, pages);
            runContext.metric(Counter.of("items", collector.count));

            return Output.builder()
                .rows(rFetchType == FetchType.FETCH ? collector.rows : null)
                .row(rFetchType == FetchType.FETCH_ONE ? collector.firstRow : null)
                .uri(uri)
                .count(collector.count)
                .totalCount(totalCount)
                .context(context)
                .nextLink(nextLink)
                .deltaLink(collector.deltaLink)
                .build();
        } finally {
            collector.close();
        }
    }

    // An object body is rendered value by value, so that a quote in a rendered value cannot break the JSON or add fields
    private Object renderBody(RunContext runContext) throws IllegalVariableEvaluationException {
        if (body == null) {
            return null;
        }
        try {
            return runContext.render(body).asMap(String.class, Object.class);
        } catch (IllegalVariableEvaluationException e) {
            // not an object (a list, a scalar, or an expression rendering one): rendered as a whole
            return runContext.render(body).as(Object.class).orElse(null);
        }
    }

    private Output singleObject(RunContext runContext, Object object, FetchType rFetchType) throws Exception {
        var context = object instanceof Map<?, ?> map ? stringValue(map.get("@odata.context")) : null;
        var output = Output.builder().count(1).context(context);
        switch (rFetchType) {
            case FETCH -> output.rows(List.of(object));
            case FETCH_ONE -> output.row(object);
            case STORE -> {
                var file = runContext.workingDir().createTempFile(".ion").toFile();
                try (var writer = ionWriter(file)) {
                    appendIon(writer, List.of(object));
                }
                output.uri(putFile(runContext, file));
            }
            case NONE -> {
            }
        }
        return output.build();
    }

    static boolean isCollection(Object response) {
        if (!(response instanceof Map<?, ?> map) || !(map.get("value") instanceof List<?>)) {
            return false;
        }
        return map.keySet().stream().allMatch(k -> "value".equals(k) || String.valueOf(k).startsWith("@"));
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static final class Collector implements AutoCloseable {
        private final RunContext runContext;
        private final FetchType fetchType;
        private final int maxItems;
        private final List<Object> rows = new ArrayList<>();
        private Object firstRow;
        private int count;
        private boolean truncated;
        private String deltaLink;
        private File file;
        private OutputStream writer;

        Collector(RunContext runContext, FetchType fetchType, int maxItems) throws Exception {
            this.runContext = runContext;
            this.fetchType = fetchType;
            this.maxItems = maxItems;
            if (fetchType == FetchType.STORE) {
                this.file = runContext.workingDir().createTempFile(".ion").toFile();
                this.writer = ionWriter(file);
            }
        }

        String add(Map<String, Object> page) throws Exception {
            var values = page.get("value") instanceof List<?> list ? list : List.of();
            var accepted = new ArrayList<Object>();
            for (var value : values) {
                if (count >= maxItems) {
                    truncated = true;
                    break;
                }
                accepted.add(value);
                count++;
            }
            if (firstRow == null && !accepted.isEmpty()) {
                firstRow = accepted.getFirst();
            }
            switch (fetchType) {
                case FETCH -> rows.addAll(accepted);
                case STORE -> appendIon(writer, accepted);
                default -> {
                }
            }
            if (page.get("@odata.deltaLink") != null) {
                deltaLink = stringValue(page.get("@odata.deltaLink"));
            }
            return stringValue(page.get("@odata.nextLink"));
        }

        boolean isFull() {
            return count >= maxItems;
        }

        URI finish() throws Exception {
            if (writer == null) {
                return null;
            }
            writer.close();
            writer = null;
            return putFile(runContext, file);
        }

        @Override
        public void close() throws Exception {
            if (writer != null) {
                writer.close();
            }
        }
    }

    @Builder(toBuilder = true)
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Collection items, or the single object returned (FETCH)")
        private final List<Object> rows;

        @Schema(title = "First collection item, or the single object returned (FETCH_ONE)")
        private final Object row;

        @Schema(title = "URI of the ION file with the items (STORE), or of the raw content for non-JSON responses")
        private final URI uri;

        @Schema(title = "Number of items retrieved", description = "`1` for a single object, `0` for an empty response.")
        private final int count;

        @Schema(title = "Total number of items reported by Graph (`@odata.count`)", description = "Only set when `$count=true` is requested.")
        private final Long totalCount;

        @Schema(title = "OData context of the response (`@odata.context`)")
        private final String context;

        @Schema(title = "Link to the next page (`@odata.nextLink`)", description = "Set when the pagination stopped at the end of a page before the last one (`fetchAllPages: false` or `maxItems` reached exactly at the end of a page).")
        private final String nextLink;

        @Schema(
            title = "Headers of the response",
            description = "Lower-case header names, each with the list of its values. Useful for the responses without body, e.g. `{{ outputs.create.headers.location[0] }}` to follow a long-running operation answered with HTTP 202 (team creation, file copy)."
        )
        private final Map<String, List<String>> headers;

        @Schema(title = "Delta link of a delta query (`@odata.deltaLink`)", description = "Set on the last page of a delta query (e.g. `/users/delta`): use it as `path` in the next run to get only the changes since this one.")
        private final String deltaLink;
    }
}
