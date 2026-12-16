package io.kestra.plugin.microsoft365.graph;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Metric;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.executions.metrics.Counter;
import io.kestra.core.models.property.Data;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static io.kestra.core.utils.Rethrow.throwFunction;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Run many Microsoft Graph requests with JSON batching",
    description = """
        Sends any number of Microsoft Graph requests through the JSON batching endpoint (`$batch`).

        The task takes care of everything Graph batching requires:
        - requests are split automatically into batches of at most 20 (the Graph limit, see `batchSize`);
        - requests linked by `dependsOn` are always kept in the same batch, so Graph runs them in order, and get a batch of
          their own, since Graph does not support a batch mixing unrelated dependency chains;
        - throttled requests inside a batch (HTTP 429), and unavailable reads (HTTP 503 and 504 on a `GET`), are resent
          in a later batch after waiting for their `Retry-After` delay, up to `maxRetries` times; requests that failed
          only because a resent dependency failed (HTTP 424) are resent with it, provided their other dependencies
          succeeded. With `retryMode: TRANSIENT_ERRORS`, writes answered with HTTP 503 and 504 are resent too: only use
          it when every write can safely run twice, since Graph can answer 503 or 504 after running a request (a resent
          `POST` could create a duplicate);
        - the token is acquired and renewed automatically, and the `$batch` calls themselves are retried when throttled;
        - `$batch` never follows the pagination of its responses: with `fetchAllPages` (default `true`), the task fetches
          the next pages of each successful collection response (`@odata.nextLink`), whatever the method of the request,
          and merges them into its `value`, so that e.g. the members of every team are complete even for large teams;
          the `@odata.deltaLink` of a delta query, only sent on the last page, is kept in the body.

        With `failOnError: false`, a `$batch` call that fails as a whole (e.g. HTTP 400 for a malformed request, or
        Graph unavailable) does not stop the task: each request of that batch is reported with the status and the
        error of the call, so that the outputs always tell which requests were sent.

        Requests are given with `from`: an inline list, a JSON string, or the URI of an ION file such as the output of
        a previous task. With `requestTemplate`, `from` holds plain items (e.g. rows of a query) and the template
        builds one request per item, with the item as `row`. Each request has a `method` (default `GET`), a `url`
        relative to the API version (e.g. `/users/{id}`), and optionally an `id`, `headers`, a `body` and
        `dependsOn`. Missing ids are generated from the position of the request (`1`, `2`...). Characters that are not
        valid in a URL, such as the `#` of guest user principal names (`#EXT#`), are encoded.

        Each response has the `id`, `method` and `url` of its request, the HTTP `status`, the response `headers`
        and `body`, in the order of the requests.

        Note that Microsoft Graph applies its throttling limits to each request of a batch, not to the batch itself:
        batching reduces the number of HTTP round trips, not the request quota.

        The requests are sent by windows of about `windowSize` requests (default 1,000, never splitting requests
        linked by `dependsOn`): each window is sent, retried and completed with its next pages before the next one.
        With `fetchType: STORE` or `NONE`, the responses of a window are written to internal storage, or only counted,
        before the next window, so only one window of responses is held in memory, whatever the number of requests.
        The requests themselves (url, headers, body) are all read and kept in memory, to check the ids and `dependsOn`
        before anything is sent.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Get several users in a single round trip",
            full = true,
            code = """
                id: graph_batch_get_users
                namespace: company.team

                tasks:
                  - id: batch
                    type: io.kestra.plugin.microsoft365.graph.Batch
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    from:
                      - id: alice
                        url: /users/alice@contoso.com?$select=id,displayName
                      - id: bob
                        url: /users/bob@contoso.com?$select=id,displayName
                      - id: bob-manager
                        url: /users/bob@contoso.com/manager
                        dependsOn: [bob]

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.batch.responses | jq('.[] | {id, status}') }}"
                """
        ),
        @Example(
            title = "Update the department of every member of a group (thousands of PATCH requests)",
            full = true,
            code = """
                id: graph_batch_update_department
                namespace: company.team

                inputs:
                  - id: groupId
                    type: STRING
                  - id: department
                    type: STRING

                tasks:
                  - id: members
                    type: io.kestra.plugin.microsoft365.graph.Request
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    path: "/groups/{{ inputs.groupId }}/members/microsoft.graph.user"
                    queryParameters:
                      $select: id
                      $top: 999
                    fetchType: STORE

                  - id: update
                    type: io.kestra.plugin.microsoft365.graph.Batch
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    from: "{{ outputs.members.uri }}"
                    requestTemplate:
                      method: PATCH
                      url: "/users/{{ row.id }}"
                      body:
                        department: "{{ inputs.department }}"
                    concurrency: 2
                    # setting the same department twice is harmless: the PATCH can be retried on HTTP 503 and 504 too
                    retryMode: TRANSIENT_ERRORS
                    failOnError: false
                    fetchType: STORE

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.update.successCount }} updated, {{ outputs.update.errorCount }} errors"
                """
        )
    },
    metrics = {
        @Metric(name = "requests", type = Counter.TYPE, unit = "requests", description = "Number of requests sent, retries excluded"),
        @Metric(name = "errors", type = Counter.TYPE, unit = "requests", description = "Number of requests that ended with an HTTP status of 400 or more"),
        @Metric(name = "batches", type = Counter.TYPE, unit = "calls", description = "Number of `$batch` calls, retries included"),
        @Metric(name = "pages", type = Counter.TYPE, unit = "calls", description = "Number of next pages fetched to complete paginated collection responses (`fetchAllPages`)")
    }
)
public class Batch extends AbstractGraphApiTask implements RunnableTask<Batch.Output>, Data.From {
    static final int GRAPH_MAX_BATCH_SIZE = 20;
    static final int MAX_CONCURRENCY = 10;
    private static final int FAILED_DEPENDENCY = 424;
    private static final int LARGE_FETCH_WARNING = 1000;
    static final int DEFAULT_WINDOW_SIZE = 1000;
    private static final long MAX_WAIT_SECONDS = 300;

    @Schema(
        title = "Requests, or items when `requestTemplate` is set",
        description = """
            Each request has a `method` (default `GET`), a `url` (relative to the API version), and optionally an `id`,
            `headers`, a `body` and `dependsOn` (list of ids).

            """ + Data.From.DESCRIPTION,
        anyOf = {String.class, List.class, Map.class}
    )
    @NotNull
    @PluginProperty(group = "main", internalStorageURI = true)
    private Object from;

    @Schema(
        title = "Request template",
        description = """
            Template of the request to send for each item. When set, each entry of `from` is an item (any object, e.g. a row produced by a query or a transformation) rather than a request, and the
            template is rendered once per item with the item available as `row` and its position as `index`.
            This replaces a loop calling a subflow for each row: all the items are sent through batches.
            """
    )
    @PluginProperty(group = "main")
    private Property<Map<String, Object>> requestTemplate;

    @Schema(
        title = "Number of requests per batch",
        description = "Between 1 and 20 (the Microsoft Graph limit), otherwise the task fails. Default `20`."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> batchSize = Property.ofValue(GRAPH_MAX_BATCH_SIZE);

    @Schema(
        title = "Number of batches sent in parallel",
        description = "Between 1 and 10, otherwise the task fails. Default `1`. Higher values are faster but hit the Microsoft Graph throttling limits sooner (each request of a batch counts against the limits). Also the number of collections whose next pages are fetched in parallel (`fetchAllPages`)."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> concurrency = Property.ofValue(1);

    @Schema(
        title = "Maximum number of retries of a throttled request",
        description = "How many times a request inside a batch is resent when throttled or unavailable (see `retryMode`). At least `0`, otherwise the task fails. Default `5`."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> maxRetries = Property.ofValue(5);

    @Schema(
        title = "Number of requests per window",
        description = """
            The requests are sent by windows of about this many requests: each window is sent, retried and completed
            with its next pages before the next one, and with `fetchType: STORE` or `NONE` only the responses of one
            window are held in memory. A window never splits requests linked by `dependsOn`, so it can be slightly
            larger. Lower it when the responses are large (e.g. collections of thousands of items with
            `fetchAllPages`); raise it to keep more batches in flight with a high `concurrency`. At least `1`,
            otherwise the task fails. Default `1000`.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> windowSize = Property.ofValue(DEFAULT_WINDOW_SIZE);

    @Schema(
        title = "Follow the pagination of collection responses",
        description = """
            `$batch` returns only the first page of a collection. When `true` (default), for each successful collection
            response (a `value` array and only `@` annotations besides it) that has an `@odata.nextLink`, whatever the
            method of the request, the next pages are fetched with `GET` (outside of `$batch`, with the same headers as
            the request) until the last one, and their items are appended to `value`. `@odata.nextLink` is then removed
            from the body, and the annotations of the last page, such as the `@odata.deltaLink` of a delta query, are
            added to it. When `false`, responses are returned as Graph sent them.

            A next page that fails makes the task fail. With `failOnError: false`, the response is marked as failed
            instead (status of the failed page, or `502`): its body keeps the items read so far in `value`, the link of
            the page that failed in `@odata.nextLink` (to resume from it) and the `error`.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> fetchAllPages = Property.ofValue(true);

    @Schema(
        title = "Fail the task when a request fails",
        description = "When `true` (default), the task fails as soon as a request ends with an HTTP status of 400 or more, and the batches not sent yet are cancelled. When `false`, the task succeeds and the failures are reported in `errorCount` and in the responses: check the `status` of each response before using its `body`, since the body of a failed response holds an `error` and may hold partial data."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> failOnError = Property.ofValue(true);

    @Schema(
        title = "How to output the responses",
        description = """
            FETCH - outputs the responses as `responses`
            FETCH_ONE - outputs the first response as `response`
            STORE - stores the responses in an ION file and outputs its `uri`; recommended beyond a few hundred requests, since `FETCH` puts every response in the execution outputs
            NONE - only outputs the counters

            Default `FETCH`.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rBatchSize = requireBetween("batchSize", runContext.render(batchSize).as(Integer.class).orElse(GRAPH_MAX_BATCH_SIZE), 1, GRAPH_MAX_BATCH_SIZE);
        var rConcurrency = requireBetween("concurrency", runContext.render(concurrency).as(Integer.class).orElse(1), 1, MAX_CONCURRENCY);
        var rMaxRetries = requireBetween("maxRetries", runContext.render(maxRetries).as(Integer.class).orElse(5), 0, Integer.MAX_VALUE);
        var rWindowSize = requireBetween("windowSize", runContext.render(windowSize).as(Integer.class).orElse(DEFAULT_WINDOW_SIZE), 1, Integer.MAX_VALUE);
        var rFailOnError = runContext.render(failOnError).as(Boolean.class).orElse(true);
        var rFetchAllPages = runContext.render(fetchAllPages).as(Boolean.class).orElse(true);
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rVersion = renderApiVersion(runContext);
        var rRetryMode = renderRetryMode(runContext);

        var api = graphApi(runContext);
        var items = loadItems(runContext, api, rVersion);
        if (items.isEmpty()) {
            runContext.logger().info("No request to send");
            return Output.builder().count(0).successCount(0).errorCount(0).build();
        }

        var windows = windows(items, dependencyGroups(items, rBatchSize), rWindowSize);
        runContext.logger().info("Sending {} Microsoft Graph requests in batches of up to {} ({} parallel), in {} window(s)",
            items.size(), rBatchSize, rConcurrency, windows.size());

        var batchUrl = api.url(rVersion, "$batch", null);
        var stats = new Stats();
        var executor = Executors.newFixedThreadPool(rConcurrency);
        try (var sink = new ResponseSink(runContext, rFetchType)) {
            try {
                for (var window : windows) {
                    var results = sendWindow(runContext, api, batchUrl, window.groups(), executor, rBatchSize, rMaxRetries, rRetryMode, rFailOnError, stats);
                    if (rFetchAllPages) {
                        stats.pages += followNextLinks(runContext, api, window.items(), results, rFailOnError, executor);
                    }
                    for (var item : window.items()) {
                        sink.add(response(item, results.get(item.id())));
                    }
                }
            } catch (Exception e) {
                // a fatal error or a kill: the queued batches must not be sent
                executor.shutdownNow();
                throw e;
            } finally {
                executor.close();
            }

            runContext.metric(Counter.of("requests", sink.count));
            runContext.metric(Counter.of("errors", sink.errorCount));
            runContext.metric(Counter.of("batches", stats.batchCalls));
            runContext.metric(Counter.of("pages", stats.pages));
            runContext.logger().info("{} requests sent in {} batch call(s): {} succeeded, {} failed, {} retried, {} extra page(s) fetched",
                sink.count, stats.batchCalls, sink.count - sink.errorCount, sink.errorCount, stats.retried, stats.pages);

            if (rFailOnError && sink.errorCount > 0) {
                throw new IllegalStateException("%d of %d Microsoft Graph batch requests failed. First failures: %s. Set `failOnError: false` to get the status of each request in the outputs instead."
                    .formatted(sink.errorCount, sink.count, describe(sink.firstErrors)));
            }
            return sink.output();
        }
    }

    /** Sends the dependency groups of a window, resending the throttled requests, and returns the final responses by id. */
    private static Map<String, Map<String, Object>> sendWindow(RunContext runContext, GraphApiClient api, String batchUrl, List<List<BatchItem>> groups,
                                                               ExecutorService executor, int batchSize, int maxRetries, RetryMode retryMode,
                                                               boolean failOnError, Stats stats) throws Exception {
        var results = new HashMap<String, Map<String, Object>>();
        var pending = groups;
        for (int attempt = 0; !pending.isEmpty(); attempt++) {
            var chunks = pack(pending, batchSize);
            stats.batchCalls += chunks.size();

            var futures = new ArrayList<Future<Map<String, Map<String, Object>>>>();
            for (var chunk : chunks) {
                futures.add(executor.submit(() -> sendBatch(api, batchUrl, chunk)));
            }
            var responses = new HashMap<String, Map<String, Object>>();
            for (var i = 0; i < futures.size(); i++) {
                try {
                    var chunkResponses = futures.get(i).get();
                    responses.putAll(chunkResponses);
                    if (failOnError) {
                        failOnFinalError(chunks.get(i), chunkResponses, retryMode, attempt < maxRetries);
                    }
                } catch (ExecutionException e) {
                    var cause = e.getCause() instanceof Exception c ? c : e;
                    if (failOnError) {
                        throw cause;
                    }
                    // the other batches may already have run: report this one instead of losing every result
                    runContext.logger().warn("A $batch call of {} request(s) failed: {}", chunks.get(i).size(), cause.getMessage());
                    responses.putAll(batchFailure(chunks.get(i), cause));
                }
            }

            var retryable = attempt < maxRetries;
            var next = new ArrayList<List<BatchItem>>();
            long waitSeconds = 0;
            for (var group : pending) {
                var resend = retryable ? toResend(group, responses, retryMode) : Set.<String>of();
                var toRetry = new ArrayList<BatchItem>();
                for (var item : group) {
                    var response = responses.get(item.id());
                    if (resend.contains(item.id())) {
                        toRetry.add(item);
                        if (status(response) != FAILED_DEPENDENCY) {
                            waitSeconds = Math.max(waitSeconds, retryAfterSeconds(response, attempt));
                        }
                    } else {
                        results.put(item.id(), response);
                    }
                }
                if (!toRetry.isEmpty()) {
                    next.add(withoutSucceededDependencies(toRetry));
                }
            }

            pending = next;
            if (!pending.isEmpty()) {
                var count = pending.stream().mapToInt(List::size).sum();
                stats.retried += count;
                runContext.logger().warn("{} request(s) throttled or unavailable, retrying in {}s (attempt {}/{})", count, waitSeconds, attempt + 1, maxRetries);
                Thread.sleep(Duration.ofSeconds(waitSeconds).toMillis());
            }
        }
        return results;
    }

    /**
     * With {@code failOnError}, stops at the first request that failed for good (not resent), so that the batches still
     * queued are not sent: the caller cancels them.
     */
    private static void failOnFinalError(List<BatchItem> chunk, Map<String, Map<String, Object>> responses, RetryMode retryMode, boolean retryable) {
        for (var item : chunk) {
            var status = status(responses.get(item.id()));
            var resent = retryable && (retryMode.retries(status, item.method()) || status == FAILED_DEPENDENCY);
            if (responses.get(item.id()) != null && !isSuccess(status) && !resent) {
                throw new IllegalStateException("Microsoft Graph batch request failed, the remaining requests were not sent: %s. Set `failOnError: false` to send every request and get the status of each one in the outputs instead."
                    .formatted(describe(List.of(response(item, responses.get(item.id()))))));
            }
        }
    }

    private static Map<String, Object> response(BatchItem item, Map<String, Object> raw) {
        var response = new LinkedHashMap<String, Object>();
        response.put("id", item.id());
        response.put("method", item.method());
        response.put("url", item.url());
        if (raw == null) {
            response.put("status", 0);
            response.put("body", Map.of("error", Map.of("code", "missingResponse", "message", "Microsoft Graph returned no response for this request")));
        } else {
            response.put("status", status(raw));
            response.put("headers", raw.get("headers"));
            response.put("body", raw.get("body"));
        }
        return response;
    }

    /** A contiguous range of requests made of whole dependency groups. */
    record Window(List<BatchItem> items, List<List<BatchItem>> groups) {
    }

    /**
     * Splits the requests into windows of about {@code size} requests, keeping their order: a window only ends where
     * no dependency group spans the boundary, so that requests linked by {@code dependsOn} are always sent together.
     */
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

    private static int requireBetween(String property, int value, int min, int max) {
        if (value < min || value > max) {
            var range = max == Integer.MAX_VALUE ? "greater than or equal to %d".formatted(min) : "between %d and %d".formatted(min, max);
            throw new IllegalArgumentException("`%s` must be %s, got %d".formatted(property, range, value));
        }
        return value;
    }

    /**
     * Ids of the requests of a dependency group to resend: the ones whose status is retried by the retry mode, and the
     * ones that failed only because one of them failed (HTTP 424). A request is resent only when each of its
     * dependencies is either resent or succeeded: if one of them failed for good, Graph must not run the request without it.
     */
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

    /** One synthetic response per request of a {@code $batch} call that failed as a whole. */
    private static Map<String, Map<String, Object>> batchFailure(List<BatchItem> chunk, Exception cause) {
        var status = cause instanceof GraphRequestException g ? g.getStatusCode() : 0;
        var responses = new HashMap<String, Map<String, Object>>();
        for (var item : chunk) {
            var response = new LinkedHashMap<String, Object>();
            response.put("id", item.id());
            response.put("status", status);
            response.put("body", Map.of("error", Map.of("code", "batchFailed", "message", String.valueOf(cause.getMessage()))));
            responses.put(item.id(), response);
        }
        return responses;
    }

    /** Reads the source and builds the requests, rendering the template for each item. */
    private List<BatchItem> loadItems(RunContext runContext, GraphApiClient api, ApiVersion version) throws Exception {
        if (from == null) {
            throw new IllegalArgumentException("`from` must be set to a list of requests, a JSON string or the URI of an ION file");
        }
        // skipCache: the template is rendered again for each item (a template deserialized from a flow has no value,
        // so skipCache returns a property without cache on Kestra 1.x and 2.x). Property.asMap rather than
        // runContext.render(...), which would validate the whole task again for each item.
        var template = requestTemplate != null ? requestTemplate.skipCache() : null;
        var index = new AtomicInteger();
        var requests = Data.from(from).read(runContext)
            .map(throwFunction(row -> template == null
                ? row
                : Property.<Map<String, Object>, String, Object>asMap(template, runContext, String.class, Object.class, Map.of("row", row, "index", index.getAndIncrement()))))
            .collectList()
            .block();
        return requests == null ? List.of() : toItems(api, version, requests);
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
            throw new IllegalArgumentException("Duplicate request id '%s'; ids must be unique".formatted(id));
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
                throw new IllegalArgumentException(("Request '%s' has a `body` string that is not valid JSON: give a JSON object, or a base64-encoded body "
                    + "with its `Content-Type` header, as Microsoft Graph requires for non-JSON bodies inside a batch").formatted(id));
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

    /**
     * Packs dependency groups into batches of at most batchSize requests, never splitting a group. Graph does not
     * support a batch mixing unrelated dependency chains, so a group linked by {@code dependsOn} gets its own batch and
     * only independent requests share one.
     */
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

    /**
     * Drops the dependencies on requests that are not resent: {@link #toResend} only resends a request whose
     * dependencies are resent or succeeded, so these ones succeeded.
     */
    private static List<BatchItem> withoutSucceededDependencies(List<BatchItem> group) {
        var ids = new HashSet<String>();
        group.forEach(item -> ids.add(item.id()));
        return group.stream()
            .map(item -> item.withDependsOn(item.dependsOn().stream().filter(ids::contains).toList()))
            .toList();
    }

    private static Map<String, Map<String, Object>> sendBatch(GraphApiClient api, String batchUrl, List<BatchItem> chunk) throws Exception {
        var payload = Map.of("requests", chunk.stream().map(BatchItem::toJson).toList());
        // a $batch call made only of GET requests is retried like a GET when Graph is unavailable
        var readOnly = chunk.stream().allMatch(item -> "GET".equals(item.method()));
        var raw = api.send(HttpMethodType.POST.toKiota(), batchUrl, Map.of(), JacksonMapper.ofJson().writeValueAsBytes(payload),
            "send a batch of %d requests".formatted(chunk.size()), readOnly);

        var responses = new HashMap<String, Map<String, Object>>();
        var parsed = GraphApiClient.parseJson(raw).orElse(Map.of());
        if (parsed instanceof Map<?, ?> map && map.get("responses") instanceof List<?> list) {
            for (var entry : list) {
                if (entry instanceof Map<?, ?> response && response.get("id") != null) {
                    @SuppressWarnings("unchecked")
                    var typed = (Map<String, Object>) response;
                    responses.put(String.valueOf(response.get("id")), typed);
                }
            }
        }
        return responses;
    }

    /**
     * Completes the paginated collection responses: {@code $batch} only returns the first page of a collection, with an
     * {@code @odata.nextLink} that has to be fetched outside of the batch. The next pages go through the SDK request
     * adapter, so they get the token renewal and the retry on throttling like {@link Request}. Up to
     * {@code concurrency} collections are completed in parallel, the pages of one collection being read in order.
     *
     * @return the number of extra pages fetched
     */
    private static int followNextLinks(RunContext runContext, GraphApiClient api, List<BatchItem> items,
                                       Map<String, Map<String, Object>> results, boolean failOnError, ExecutorService executor) throws Exception {
        var paginated = items.stream().filter(item -> hasNextPage(item, results.get(item.id()))).toList();
        if (paginated.isEmpty()) {
            return 0;
        }

        var pages = new AtomicInteger();
        var futures = new LinkedHashMap<BatchItem, Future<Pages>>();
        for (var item : paginated) {
            var response = results.get(item.id());
            futures.put(item, executor.submit(() -> allPages(runContext, api, item, response, pages)));
        }

        for (var entry : futures.entrySet()) {
            var item = entry.getKey();
            var response = results.get(item.id());
            Pages read;
            try {
                read = entry.getValue().get();
            } catch (ExecutionException e) {
                throw e.getCause() instanceof Exception cause ? cause : e;
            }

            var body = new LinkedHashMap<String, Object>();
            ((Map<?, ?>) response.get("body")).forEach((k, v) -> body.put(String.valueOf(k), v));
            body.remove("@odata.nextLink");
            body.putAll(read.lastAnnotations());
            body.put("value", read.values());

            var merged = new LinkedHashMap<String, Object>(response);
            if (read.error() != null) {
                if (failOnError) {
                    throw read.error();
                }
                runContext.logger().warn("Request '{}': could not fetch all the pages: {}", item.id(), read.error().getMessage());
                // the items already read are kept, with the link of the page that failed, so that the caller can resume
                body.put("@odata.nextLink", read.failedLink());
                body.put("error", Map.of("code", "nextPageFailed", "message", String.valueOf(read.error().getMessage())));
                merged.put("status", read.error() instanceof GraphRequestException g && g.getStatusCode() > 0 ? g.getStatusCode() : 502);
            }
            merged.put("body", body);
            results.put(item.id(), merged);
        }
        return pages.get();
    }

    private static boolean hasNextPage(BatchItem item, Map<String, Object> response) {
        // like Request: any successful collection response is paginated, whatever the method (next pages are always GET)
        return isSuccess(status(response))
            && response.get("body") instanceof Map<?, ?> body
            && Request.isCollection(body)
            && body.get("@odata.nextLink") != null;
    }

    /**
     * Items of all the pages of a collection, the first one included, and the annotations of the last page read (e.g.
     * {@code @odata.deltaLink}, which Graph only sends on the last page). When a page fails, the items read so far are
     * returned with the link of the failed page and the error.
     */
    record Pages(List<Object> values, Map<String, Object> lastAnnotations, String failedLink, RuntimeException error) {}

    private static Pages allPages(RunContext runContext, GraphApiClient api, BatchItem item, Map<String, Object> response, AtomicInteger pages) {
        var body = (Map<?, ?>) response.get("body");
        var values = new ArrayList<Object>((List<?>) body.get("value"));
        var headers = new LinkedHashMap<>(item.headers());
        headers.keySet().removeIf("content-type"::equalsIgnoreCase);

        var nextLink = String.valueOf(body.get("@odata.nextLink"));
        var page = 1;
        while (nextLink != null) {
            page++;
            try {
                var next = GraphApiClient.nextPage(api, nextLink, headers,
                    "fetch page %d of the batch request '%s' (%s)".formatted(page, item.id(), item.url()));
                values.addAll((List<?>) next.get("value"));
                pages.incrementAndGet();
                nextLink = next.get("@odata.nextLink") != null ? String.valueOf(next.get("@odata.nextLink")) : null;
                if (nextLink == null) {
                    var annotations = new LinkedHashMap<String, Object>();
                    next.forEach((k, v) -> {
                        var key = String.valueOf(k);
                        if (key.startsWith("@") && !key.equals("@odata.nextLink")) {
                            annotations.put(key, v);
                        }
                    });
                    runContext.logger().debug("Request '{}': {} items over {} page(s)", item.id(), values.size(), page);
                    return new Pages(values, annotations, null, null);
                }
            } catch (GraphRequestException | IllegalStateException e) {
                return new Pages(values, Map.of(), nextLink, e);
            } catch (IOException e) {
                return new Pages(values, Map.of(), nextLink, new IllegalStateException("Request '%s': page %d could not be read: %s".formatted(item.id(), page, e.getMessage()), e));
            }
        }
        return new Pages(values, Map.of(), null, null);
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

    private static long retryAfterSeconds(Map<String, Object> response, int attempt) {
        var headers = response != null && response.get("headers") instanceof Map<?, ?> h ? h : Map.of();
        @SuppressWarnings("unchecked")
        var typed = (Map<String, ?>) headers;
        var fromHeader = GraphApiClient.header(typed, "Retry-After").flatMap(Batch::parseLong);
        // exponential backoff when Graph does not say how long to wait: 2, 4, 8... seconds
        var seconds = fromHeader.orElse((long) Math.pow(2, attempt + 1));
        return Math.min(MAX_WAIT_SECONDS, Math.max(1, seconds));
    }

    private static Optional<Long> parseLong(String value) {
        try {
            return Optional.of(Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String describe(List<Map<String, Object>> errors) {
        var parts = new ArrayList<String>();
        for (var error : errors) {
            var message = "";
            if (error.get("body") instanceof Map<?, ?> body && body.get("error") instanceof Map<?, ?> e) {
                message = " %s: %s".formatted(e.get("code"), e.get("message"));
            }
            parts.add("[%s %s %s -> HTTP %s%s]".formatted(error.get("id"), error.get("method"), error.get("url"), error.get("status"), message));
        }
        return String.join(", ", parts);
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

    private static final class Stats {
        private int batchCalls;
        private int retried;
        private int pages;
    }

    /**
     * Receives the responses window by window, in the order of the requests, and keeps only what the fetch type needs:
     * with STORE they are written to an ION file as they come, with NONE they are only counted.
     */
    private static final class ResponseSink implements AutoCloseable {
        private static final int MAX_REPORTED_ERRORS = 5;

        private final RunContext runContext;
        private final FetchType fetchType;
        private final List<Map<String, Object>> responses = new ArrayList<>();
        private final List<Map<String, Object>> firstErrors = new ArrayList<>();
        private Map<String, Object> first;
        private int count;
        private int errorCount;
        private File file;
        private OutputStream writer;

        ResponseSink(RunContext runContext, FetchType fetchType) throws IOException {
            this.runContext = runContext;
            this.fetchType = fetchType;
            if (fetchType == FetchType.STORE) {
                this.file = runContext.workingDir().createTempFile(".ion").toFile();
                this.writer = ionWriter(file);
            }
        }

        void add(Map<String, Object> response) throws IOException {
            count++;
            if (!isSuccess(status(response))) {
                errorCount++;
                if (firstErrors.size() < MAX_REPORTED_ERRORS) {
                    firstErrors.add(response);
                }
            }
            switch (fetchType) {
                case FETCH -> responses.add(response);
                case FETCH_ONE -> {
                    if (first == null) {
                        first = response;
                    }
                }
                case STORE -> appendIon(writer, List.of(response));
                case NONE -> {
                }
            }
        }

        Output output() throws IOException {
            var output = Output.builder()
                .count(count)
                .successCount(count - errorCount)
                .errorCount(errorCount);
            switch (fetchType) {
                case FETCH -> {
                    if (count > LARGE_FETCH_WARNING) {
                        runContext.logger().warn("{} responses are put in the execution outputs: set `fetchType: STORE` to write them to internal storage instead", count);
                    }
                    output.responses(responses);
                }
                case FETCH_ONE -> output.response(first);
                case STORE -> {
                    writer.close();
                    writer = null;
                    output.uri(putFile(runContext, file));
                }
                case NONE -> {
                }
            }
            return output.build();
        }

        @Override
        public void close() throws IOException {
            if (writer != null) {
                writer.close();
            }
        }
    }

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

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Responses, in the order of the requests (FETCH)", description = "Each response has `id`, `method`, `url`, `status`, `headers` and `body`.")
        private final List<Map<String, Object>> responses;

        @Schema(title = "First response (FETCH_ONE)")
        private final Map<String, Object> response;

        @Schema(title = "URI of the ION file with the responses (STORE)")
        private final URI uri;

        @Schema(title = "Number of requests")
        private final int count;

        @Schema(title = "Number of requests that succeeded (HTTP status below 400)")
        private final int successCount;

        @Schema(title = "Number of requests that failed (HTTP status 400 or more)")
        private final int errorCount;
    }
}
