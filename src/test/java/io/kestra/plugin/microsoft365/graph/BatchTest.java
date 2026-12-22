package io.kestra.plugin.microsoft365.graph;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.serializers.YamlParser;
import jakarta.inject.Inject;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.utils.IdUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class BatchTest extends AbstractGraphApiTest {
    private static final String BATCH = GRAPH + "/$batch";

    @Inject
    private ModelValidator modelValidator;

    @Test
    void flowUsingEveryPropertyIsValid() {
        var flow = YamlParser.parse("""
            id: graph_batch
            namespace: io.kestra.tests
            tasks:
              - id: from_file
                type: io.kestra.plugin.microsoft365.graph.Batch
                tenantId: "{{ secret('TENANT') }}"
                clientId: "{{ secret('CLIENT') }}"
                clientSecret: "{{ secret('SECRET') }}"
                apiVersion: V1_0
                from: "kestra:///io/kestra/tests/members.ion"
                requestTemplate:
                  id: "{{ row.member_key }}"
                  method: POST
                  url: "/teams/{{ row.team_id }}/members"
                  body:
                    "@odata.type": "#microsoft.graph.aadUserConversationMember"
                    roles: []
                    user@odata.bind: "https://graph.microsoft.com/v1.0/users('{{ row.entra_id }}')"
                batchSize: 5
                concurrency: 2
                maxRetries: 3
                windowSize: 500
                retryMode: TRANSIENT_ERRORS
                fetchAllPages: false
                failOnError: false
                fetchType: STORE
              - id: inline
                type: io.kestra.plugin.microsoft365.graph.Batch
                tenantId: "{{ secret('TENANT') }}"
                clientId: "{{ secret('CLIENT') }}"
                clientSecret: "{{ secret('SECRET') }}"
                from:
                  - id: me
                    url: /me
                  - id: groups
                    url: /groups?$top=5
                    dependsOn: [me]
            """, Flow.class);

        assertThat(modelValidator.isValid(flow).map(Throwable::getMessage).orElse(null), nullValue());
    }

    private static Batch.BatchBuilder<?, ?> batch(List<Map<String, Object>> requests) {
        return Batch.builder().id(IdUtils.create()).type(Batch.class.getName()).from(new ArrayList<Object>(requests));
    }

    @Test
    void buildsRequestsFromItemsWithTemplate() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[{\"id\":\"1\",\"status\":202},{\"id\":\"2\",\"status\":202}]}")));
        var runContext = runContext();
        var file = runContext.workingDir().createTempFile(".ion").toFile();
        try (var writer = AbstractGraphApiTask.ionWriter(file)) {
            AbstractGraphApiTask.appendIon(writer, List.of(
                Map.of("team_name", "IUTA-INFO_AA26", "team_description", "Equipe 1"),
                Map.of("team_name", "IUTA-GEA_AA26", "team_description", "Equipe 2")
            ));
        }
        var uri = runContext.storage().putFile(file);

        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(uri.toString())
            .requestTemplate(template(Map.of(
                "method", "POST",
                "url", "/teams",
                "body", Map.of(
                    "template@odata.bind", "https://graph.microsoft.com/v1.0/teamsTemplates('standard')",
                    "displayName", "{{ row.team_name }}",
                    "description", "{{ row.team_description }} #{{ index }}"
                )
            )))
            .build()).run(runContext);

        assertThat(output.getSuccessCount(), is(2));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[
              {"id":"1","method":"POST","url":"/teams","headers":{"Content-Type":"application/json"},
               "body":{"template@odata.bind":"https://graph.microsoft.com/v1.0/teamsTemplates('standard')","displayName":"IUTA-INFO_AA26","description":"Equipe 1 #0"}},
              {"id":"2","method":"POST","url":"/teams","headers":{"Content-Type":"application/json"},
               "body":{"template@odata.bind":"https://graph.microsoft.com/v1.0/teamsTemplates('standard')","displayName":"IUTA-GEA_AA26","description":"Equipe 2 #1"}}
            ]}""")));
    }

    private static String ok(String id, String body) {
        return "{\"id\":\"%s\",\"status\":200,\"headers\":{\"Content-Type\":\"application/json\"},\"body\":%s}".formatted(id, body);
    }

    @Test
    void sendsOneBatchWithGeneratedIdsAndRelativeUrls() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s,%s]}".formatted(
            ok("2", "{\"id\":\"b\"}"), ok("1", "{\"id\":\"a\"}")))));

        var output = withWireMock(batch(List.of(
            Map.of("url", "/users/a"),
            Map.of("url", "%s/v1.0/users/b".formatted(wm.baseUrl()))
        )).build()).run(runContext());

        assertThat(output.getCount(), is(2));
        assertThat(output.getSuccessCount(), is(2));
        // ordered like the requests, not like the batch responses
        assertThat(output.getResponses().stream().map(r -> r.get("id")).toList(), contains("1", "2"));
        assertThat(((Map<?, ?>) output.getResponses().getFirst().get("body")).get("id"), is("a"));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[{"id":"1","method":"GET","url":"/users/a"},{"id":"2","method":"GET","url":"/users/b"}]}""")));
    }

    @Test
    void splitsIntoBatchesOfTwenty() throws Exception {
        // echoes one 204 response per request of each batch
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"responses\":[{{#each (jsonPath request.body '$.requests') as |r|}}{\"id\":\"{{r.id}}\",\"status\":204}{{#unless @last}},{{/unless}}{{/each}}]}")
            .withTransformers("response-template")));

        var requests = new ArrayList<Map<String, Object>>();
        IntStream.rangeClosed(1, 45).forEach(i -> requests.add(Map.of("method", "DELETE", "url", "/groups/g/members/%d/$ref".formatted(i))));

        var output = withWireMock(batch(requests).fetchType(Property.ofValue(FetchType.NONE)).build()).run(runContext());

        assertThat(output.getCount(), is(45));
        assertThat(output.getSuccessCount(), is(45));
        wm.verify(3, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void retriesThrottledRequestsWithTheirFailedDependents() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("throttle").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson("{\"responses\":[{\"id\":\"create\",\"status\":429,\"headers\":{\"Retry-After\":\"1\"},\"body\":{\"error\":{\"code\":\"TooManyRequests\"}}},{\"id\":\"add\",\"status\":424}]}"))
            .willSetStateTo("retried"));
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("throttle").whenScenarioStateIs("retried")
            .willReturn(okJson("{\"responses\":[%s,%s]}".formatted(ok("create", "{\"id\":\"g1\"}"), ok("add", "{}")))));

        var output = withWireMock(batch(List.of(
            Map.of("id", "create", "method", "POST", "url", "/groups", "body", Map.of("displayName", "G")),
            Map.of("id", "add", "method", "POST", "url", "/groups/g1/members/$ref", "dependsOn", List.of("create"))
        )).build()).run(runContext());

        assertThat(output.getSuccessCount(), is(2));
        assertThat(output.getErrorCount(), is(0));
        wm.verify(2, postRequestedFor(urlPathEqualTo(BATCH)));
        // only the throttled request and its dependent are resent, with their dependency kept
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[
              {"id":"create","method":"POST","url":"/groups","headers":{"Content-Type":"application/json"},"body":{"displayName":"G"}},
              {"id":"add","method":"POST","url":"/groups/g1/members/$ref","dependsOn":["create"]}
            ]}""")));
    }

    @Test
    void failsOnErrorByDefault() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson(
            "{\"responses\":[{\"id\":\"1\",\"status\":403,\"body\":{\"error\":{\"code\":\"Authorization_RequestDenied\",\"message\":\"Insufficient privileges\"}}}]}")));

        var task = withWireMock(batch(List.of(Map.of("method", "DELETE", "url", "/users/x"))).build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("Authorization_RequestDenied"));
    }

    @Test
    void reportsErrorsWhenFailOnErrorIsFalse() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson(
            "{\"responses\":[%s,{\"id\":\"2\",\"status\":404,\"body\":{\"error\":{\"code\":\"NotFound\"}}}]}".formatted(ok("1", "{}")))));
        var runContext = runContext();

        var output = withWireMock(batch(List.of(Map.of("url", "/users/a"), Map.of("url", "/users/b")))
            .failOnError(Property.ofValue(false))
            .fetchType(Property.ofValue(FetchType.STORE))
            .build()).run(runContext);

        assertThat(output.getSuccessCount(), is(1));
        assertThat(output.getErrorCount(), is(1));
        assertThat(readIon(runContext, output.getUri()), hasSize(2));
    }

    /** Answers each $batch call with one response per request, echoing its url in the body. */
    private static void echoBatch(int status) {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody(("{\"responses\":[{{#each (jsonPath request.body '$.requests') as |r|}}"
                + "{\"id\":\"{{r.id}}\",\"status\":%d,\"body\":{\"url\":\"{{r.url}}\"}}{{#unless @last}},{{/unless}}{{/each}}]}").formatted(status))
            .withTransformers("response-template")));
    }

    private static List<Map<String, Object>> getRequests(int count) {
        var requests = new ArrayList<Map<String, Object>>();
        IntStream.rangeClosed(1, count).forEach(i -> requests.add(Map.of("id", "r" + i, "url", "/users/" + i)));
        return requests;
    }

    @ParameterizedTest
    @CsvSource({
        "45, 20, 3",  // default
        "45, 5, 9",   // smaller batches, e.g. for team creation
        "45, 1, 45",
        "20, 20, 1",
    })
    void batchSizeControlsTheNumberOfCalls(int requests, int batchSize, int expectedCalls) throws Exception {
        echoBatch(200);

        var output = withWireMock(batch(getRequests(requests)).batchSize(Property.ofValue(batchSize)).build()).run(runContext());

        assertThat(output.getSuccessCount(), is(requests));
        wm.verify(expectedCalls, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @ParameterizedTest
    @CsvSource({
        "batchSize, 21",
        "batchSize, 0",
        "concurrency, 0",
        "concurrency, 11",
        "maxRetries, -1",
        "windowSize, 0",
    })
    void rejectsOutOfRangeSettings(String property, int value) throws Exception {
        var builder = batch(getRequests(1));
        switch (property) {
            case "batchSize" -> builder.batchSize(Property.ofValue(value));
            case "concurrency" -> builder.concurrency(Property.ofValue(value));
            case "windowSize" -> builder.windowSize(Property.ofValue(value));
            default -> builder.maxRetries(Property.ofValue(value));
        }
        var task = withWireMock(builder.build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), allOf(containsString("`" + property + "`"), containsString("got " + value)));
        wm.verify(0, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void concurrentBatchesKeepTheRequestOrder() throws Exception {
        echoBatch(200);

        var output = withWireMock(batch(getRequests(95)).concurrency(Property.ofValue(4)).build()).run(runContext());

        assertThat(output.getCount(), is(95));
        assertThat(output.getResponses().stream().map(r -> r.get("id")).toList(),
            is(IntStream.rangeClosed(1, 95).mapToObj(i -> "r" + i).toList()));
        assertThat(output.getResponses().stream().map(r -> ((Map<?, ?>) r.get("body")).get("url")).toList(),
            is(IntStream.rangeClosed(1, 95).mapToObj(i -> "/users/" + i).toList()));
        wm.verify(5, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void stopsRetryingAfterMaxRetries() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson(
            "{\"responses\":[{\"id\":\"1\",\"status\":429,\"headers\":{\"Retry-After\":\"1\"},\"body\":{\"error\":{\"code\":\"TooManyRequests\"}}}]}")));

        var output = withWireMock(batch(List.of(Map.of("url", "/me")))
            .maxRetries(Property.ofValue(1))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        assertThat(output.getErrorCount(), is(1));
        assertThat(output.getResponses().getFirst().get("status"), is(429));
        // first call + 1 retry
        wm.verify(2, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void noRetryWhenMaxRetriesIsZero() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson(
            "{\"responses\":[{\"id\":\"1\",\"status\":503}]}")));

        var task = withWireMock(batch(List.of(Map.of("url", "/me"))).maxRetries(Property.ofValue(0)).build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("HTTP 503"));
        wm.verify(1, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void missingResponseIsReportedAsAnError() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s]}".formatted(ok("1", "{}")))));

        var output = withWireMock(batch(List.of(Map.of("url", "/a"), Map.of("url", "/b")))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        assertThat(output.getSuccessCount(), is(1));
        assertThat(output.getErrorCount(), is(1));
        var missing = output.getResponses().get(1);
        assertThat(missing.get("status"), is(0));
        assertThat(missing.get("body").toString(), containsString("missingResponse"));
    }

    @Test
    void wholeBatchErrorIsActionable() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/json")
            .withBody("{\"error\":{\"code\":\"Authorization_RequestDenied\",\"message\":\"Insufficient privileges\"}}")));

        var task = withWireMock(batch(List.of(Map.of("url", "/me"))).build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(403));
        assertThat(e.getMessage(), allOf(containsString("send a batch of 1 requests"), containsString("admin consent")));
    }

    @Test
    void jsonStringBodyIsSentAsJson() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[{\"id\":\"1\",\"status\":201}]}")));

        withWireMock(batch(List.of(Map.of("method", "post", "url", "/groups", "body", "{\"displayName\":\"G\"}")))
            .build()).run(runContext());

        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[{"id":"1","method":"POST","url":"/groups","headers":{"Content-Type":"application/json"},"body":{"displayName":"G"}}]}""")));
    }

    @Test
    void addsTeamMembersFromItemsLikeTheMembersAddFlow() throws Exception {
        echoBatch(201);
        var runContext = runContext();
        var file = runContext.workingDir().createTempFile(".ion").toFile();
        try (var writer = AbstractGraphApiTask.ionWriter(file)) {
            AbstractGraphApiTask.appendIon(writer, List.of(
                Map.of("team_id", "t1", "entra_id", "u1", "member_key", "t1|u1"),
                Map.of("team_id", "t1", "entra_id", "u2", "member_key", "t1|u2"),
                Map.of("team_id", "t2", "entra_id", "u1", "member_key", "t2|u1")
            ));
        }

        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(runContext.storage().putFile(file).toString())
            .requestTemplate(template(Map.of(
                "id", "{{ row.member_key }}",
                "method", "POST",
                "url", "/teams/{{ row.team_id }}/members",
                "body", Map.of(
                    "@odata.type", "#microsoft.graph.aadUserConversationMember",
                    "roles", List.of(),
                    "user@odata.bind", "https://graph.microsoft.com/v1.0/users('{{ row.entra_id }}')"
                )
            )))
            .fetchType(Property.ofValue(FetchType.STORE))
            .build()).run(runContext);

        assertThat(output.getSuccessCount(), is(3));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(matchingJsonPath("$.requests[2].id", equalTo("t2|u1"))));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(matchingJsonPath("$.requests[2].url", equalTo("/teams/t2/members"))));
        // the empty list survives the template rendering and the bind URL keeps its quotes
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(matchingJsonPath("$.requests[0].body", equalToJson("""
            {"@odata.type":"#microsoft.graph.aadUserConversationMember","roles":[],"user@odata.bind":"https://graph.microsoft.com/v1.0/users('u1')"}"""))));
        assertThat(readIon(runContext, output.getUri()).stream().map(r -> r.get("id")).toList(), contains("t1|u1", "t1|u2", "t2|u1"));
    }

    @Test
    void emptySourceFileSendsNothing() throws Exception {
        var runContext = runContext();
        var file = runContext.workingDir().createTempFile(".ion").toFile();

        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(runContext.storage().putFile(file).toString())
            .requestTemplate(template(Map.of("url", "/users/{{ row.id }}")))
            .build()).run(runContext);

        assertThat(output.getCount(), is(0));
        wm.verify(0, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void requiresFrom() throws Exception {
        var task = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName()).build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("`from` must be set"));
    }

    @Test
    void readsRequestsFromAJsonString() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s,%s]}".formatted(ok("a", "{}"), ok("b", "{}")))));
        var runContext = runContextFactory.of(Map.of("ids", List.of("a", "b")));

        // e.g. requests generated by a Pebble expression
        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from("[{% for id in ids %}{\"id\":\"{{ id }}\",\"url\":\"/users/{{ id }}\"}{% if not loop.last %},{% endif %}{% endfor %}]")
            .build()).run(runContext);

        assertThat(output.getSuccessCount(), is(2));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[{"id":"a","method":"GET","url":"/users/a"},{"id":"b","method":"GET","url":"/users/b"}]}""")));
    }

    @Test
    void inlineItemsWithTemplate() throws Exception {
        echoBatch(204);

        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(List.of(Map.of("user", "u1"), Map.of("user", "u2")))
            .requestTemplate(template(Map.of("method", "DELETE", "url", "/groups/g1/members/{{ row.user }}/$ref")))
            .build()).run(runContext());

        assertThat(output.getSuccessCount(), is(2));
        assertThat(output.getResponses().stream().map(r -> r.get("url")).toList(),
            contains("/groups/g1/members/u1/$ref", "/groups/g1/members/u2/$ref"));
    }

    @Test
    void keepsDependencyGroupsTogether() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        var items = BatchPlan.toItems(api, ApiVersion.V1_0, List.of(
            Map.of("id", "a", "url", "/a"),
            Map.of("id", "b", "url", "/b"),
            Map.of("id", "c", "url", "/c", "dependsOn", List.of("a")),
            Map.of("id", "d", "url", "/d", "dependsOn", "c")
        ));

        var groups = BatchPlan.dependencyGroups(items, 3);
        assertThat(groups.stream().map(g -> g.stream().map(BatchItem::id).toList()).toList(),
            contains(List.of("a", "c", "d"), List.of("b")));

        var chunks = BatchPlan.pack(groups, 3);
        assertThat(chunks, hasSize(2));

        assertThrows(IllegalArgumentException.class, () -> BatchPlan.dependencyGroups(items, 2));
    }

    @Test
    void neverMixesUnrelatedDependencyGroupsInOneBatch() {
        // Graph does not support a batch mixing unrelated dependency chains
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        var items = BatchPlan.toItems(api, ApiVersion.V1_0, List.of(
            Map.of("id", "a", "url", "/a"),
            Map.of("id", "b", "url", "/b"),
            Map.of("id", "c", "url", "/c", "dependsOn", "a"),
            Map.of("id", "d", "url", "/d", "dependsOn", "b"),
            Map.of("id", "e", "url", "/e"),
            Map.of("id", "f", "url", "/f")
        ));

        var chunks = BatchPlan.pack(BatchPlan.dependencyGroups(items, 20), 20);

        assertThat(chunks.stream().map(c -> c.stream().map(BatchItem::id).toList()).toList(),
            containsInAnyOrder(List.of("a", "c"), List.of("b", "d"), List.of("e", "f")));
    }

    @Test
    void rejectsInvalidRequests() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("method", "GET"))));
        assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("id", "1", "url", "/a"), Map.of("id", "1", "url", "/b"))));
        assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("url", "/a", "dependsOn", List.of("missing")))));
        assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("url", "https://evil.example.com/users"))));
    }

    /** A $batch answer where request `id` returns the first page of a collection, with the given next link. */
    private static void stubFirstPage(String id, String firstValues, String nextLink) {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s]}".formatted(
            ok(id, "{\"value\":%s,\"@odata.nextLink\":\"%s\"}".formatted(firstValues, nextLink))))));
    }

    private static String membersPage(String token) {
        return "%s%s/teams/t1/members?$skiptoken=%s".formatted(wm.baseUrl(), GRAPH, token);
    }

    @Test
    void followsTheNextPagesOfCollectionResponses() throws Exception {
        stubFirstPage("t1", "[{\"userId\":\"u1\"}]", membersPage("p2"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(okJson("{\"value\":[{\"userId\":\"u2\"}],\"@odata.nextLink\":\"%s\"}".formatted(membersPage("p3")))));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).withQueryParam("$skiptoken", equalTo("p3"))
            .willReturn(okJson("{\"value\":[{\"userId\":\"u3\"}]}")));

        var output = withWireMock(batch(List.of(Map.of(
            "id", "t1",
            "url", "/teams/t1/members?$top=999",
            "headers", Map.of("ConsistencyLevel", "eventual")
        ))).build()).run(runContext());

        assertThat(output.getSuccessCount(), is(1));
        var body = (Map<?, ?>) output.getResponses().getFirst().get("body");
        assertThat(((List<?>) body.get("value")).stream().map(v -> ((Map<?, ?>) v).get("userId")).toList(), contains("u1", "u2", "u3"));
        assertThat(body.containsKey("@odata.nextLink"), is(false));
        // the headers of the request are kept for the next pages
        wm.verify(2, getRequestedFor(urlPathEqualTo(GRAPH + "/teams/t1/members")).withHeader("ConsistencyLevel", equalTo("eventual")));
    }

    @Test
    void keepsTheFirstPageWhenFetchAllPagesIsFalse() throws Exception {
        stubFirstPage("t1", "[{\"userId\":\"u1\"}]", membersPage("p2"));

        var output = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members")))
            .fetchAllPages(Property.ofValue(false))
            .build()).run(runContext());

        var body = (Map<?, ?>) output.getResponses().getFirst().get("body");
        assertThat((List<?>) body.get("value"), hasSize(1));
        assertThat(body.get("@odata.nextLink"), is(membersPage("p2")));
        wm.verify(0, getRequestedFor(urlPathEqualTo(GRAPH + "/teams/t1/members")));
    }

    @Test
    void neverFollowsANextLinkOutsideOfGraph() throws Exception {
        stubFirstPage("t1", "[]", "https://evil.example.com/v1.0/teams/t1/members?$skiptoken=p2");

        var task = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members"))).build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("does not target"));
    }

    @Test
    void failedNextPageIsReportedWhenFailOnErrorIsFalse() throws Exception {
        stubFirstPage("t1", "[{\"userId\":\"u1\"}]", membersPage("p2"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"NotFound\",\"message\":\"gone\"}}")));

        var output = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members")))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        assertThat(output.getErrorCount(), is(1));
        var response = output.getResponses().getFirst();
        assertThat(response.get("status"), is(404));
        var body = (Map<?, ?>) response.get("body");
        assertThat(((Map<?, ?>) body.get("error")).get("code"), is("nextPageFailed"));
        // the items already read are kept, with the link of the failed page to resume from
        assertThat(((List<?>) body.get("value")).stream().map(v -> ((Map<?, ?>) v).get("userId")).toList(), contains("u1"));
        assertThat(body.get("@odata.nextLink"), is(membersPage("p2")));
    }

    @Test
    void failedNextPageFailsTheTaskByDefault() throws Exception {
        stubFirstPage("t1", "[{\"userId\":\"u1\"}]", membersPage("p2"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"NotFound\",\"message\":\"gone\"}}")));

        var task = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members"))).build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(404));
    }

    @Test
    void followsTheNextPagesOfCollectionsReturnedByAnyMethod() throws Exception {
        // e.g. a POST action returning a paginated collection: the next pages are read with GET, like in Request
        var nextLink = "%s%s/users/u1/getMemberGroups?$skiptoken=p2".formatted(wm.baseUrl(), GRAPH);
        stubFirstPage("1", "[\"g1\"]", nextLink);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/u1/getMemberGroups")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(okJson("{\"value\":[\"g2\"]}")));

        var output = withWireMock(batch(List.of(Map.of("method", "POST", "url", "/users/u1/getMemberGroups", "body", Map.of("securityEnabledOnly", false))))
            .build()).run(runContext());

        assertThat(((Map<?, ?>) output.getResponses().getFirst().get("body")).get("value"), is(List.of("g1", "g2")));
    }

    @Test
    void doesNotPaginateObjectsThatAreNotCollections() throws Exception {
        // an entity with a `value` property is not a collection: no next page is fetched
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s]}".formatted(
            ok("1", "{\"id\":\"x\",\"value\":[],\"@odata.nextLink\":\"%s\"}".formatted(membersPage("p2")))))));

        var output = withWireMock(batch(List.of(Map.of("url", "/some/entity"))).build()).run(runContext());

        assertThat(((Map<?, ?>) output.getResponses().getFirst().get("body")).get("@odata.nextLink"), is(membersPage("p2")));
        wm.verify(0, getRequestedFor(urlPathEqualTo(GRAPH + "/teams/t1/members")));
    }

    @Test
    void keepsTheDeltaLinkOfTheLastPage() throws Exception {
        var nextLink = "%s%s/groups/delta?$skiptoken=p2".formatted(wm.baseUrl(), GRAPH);
        var deltaLink = "%s%s/groups/delta?$deltatoken=d1".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s]}".formatted(
            ok("g", "{\"@odata.context\":\"ctx\",\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))))));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/groups/delta")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(okJson("{\"@odata.context\":\"ctx\",\"value\":[{\"id\":\"2\"}],\"@odata.deltaLink\":\"%s\"}".formatted(deltaLink))));

        var output = withWireMock(batch(List.of(Map.of("id", "g", "url", "/groups/delta?$select=id"))).build()).run(runContext());

        var body = (Map<?, ?>) output.getResponses().getFirst().get("body");
        assertThat(body.get("@odata.deltaLink"), is(deltaLink));
        assertThat(body.get("@odata.context"), is("ctx"));
        assertThat(body.containsKey("@odata.nextLink"), is(false));
        assertThat((List<?>) body.get("value"), hasSize(2));
    }

    private static String failed(String id, int status) {
        return "{\"id\":\"%s\",\"status\":%d,\"body\":{\"error\":{\"code\":\"E%d\"}}}".formatted(id, status, status);
    }

    @Test
    void neverResendsARequestWhoseOtherDependencyFailedForGood() throws Exception {
        // 'add' depends on 'owner' (404, final) and on 'create' (429, resent): Graph answered 424 because of 'owner'
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("mixed").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson("{\"responses\":[%s,{\"id\":\"create\",\"status\":429,\"headers\":{\"Retry-After\":\"1\"}},%s]}".formatted(
                failed("owner", 404), failed("add", 424))))
            .willSetStateTo("retried"));
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("mixed").whenScenarioStateIs("retried")
            .willReturn(okJson("{\"responses\":[%s]}".formatted(ok("create", "{}")))));

        var output = withWireMock(batch(List.of(
            Map.of("id", "owner", "url", "/users/missing"),
            Map.of("id", "create", "method", "POST", "url", "/groups", "body", Map.of("displayName", "G")),
            Map.of("id", "add", "method", "POST", "url", "/groups/g1/owners/$ref", "dependsOn", List.of("owner", "create"))
        )).failOnError(Property.ofValue(false)).build()).run(runContext());

        assertThat(output.getResponses().stream().map(r -> r.get("status")).toList(), contains(404, 200, 424));
        // only 'create' is resent: 'add' must not run without 'owner'
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[{"id":"create","method":"POST","url":"/groups","headers":{"Content-Type":"application/json"},"body":{"displayName":"G"}}]}""")));
    }

    @Test
    void resendsAChainOfFailedDependents() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        var items = BatchPlan.toItems(api, ApiVersion.V1_0, List.of(
            Map.of("id", "a", "url", "/a"),
            Map.of("id", "b", "url", "/b", "dependsOn", "a"),
            Map.of("id", "c", "url", "/c", "dependsOn", "b"),
            Map.of("id", "d", "url", "/d")
        ));
        Map<String, Map<String, Object>> responses = Map.of(
            "a", Map.of("status", 429), "b", Map.of("status", 424), "c", Map.of("status", 424), "d", Map.of("status", 200));

        assertThat(BatchPlan.toResend(items, responses, RetryMode.THROTTLING_ONLY), containsInAnyOrder("a", "b", "c"));
    }

    @Test
    void doesNotResendWritesOnServiceUnavailableByDefault() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s,%s]}".formatted(failed("1", 503), failed("2", 504)))));

        var output = withWireMock(batch(List.of(
                Map.of("method", "POST", "url", "/groups", "body", Map.of()),
                Map.of("method", "PATCH", "url", "/users/u1", "body", Map.of("department", "IT"))))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        assertThat(output.getErrorCount(), is(2));
        wm.verify(1, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void resendsReadsOnServiceUnavailableByDefault() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("get503").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson("{\"responses\":[{\"id\":\"1\",\"status\":503,\"headers\":{\"Retry-After\":\"1\"}},%s]}".formatted(failed("2", 503))))
            .willSetStateTo("ok"));
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("get503").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"responses\":[%s]}".formatted(ok("1", "{}")))));

        var output = withWireMock(batch(List.of(Map.of("url", "/me"), Map.of("method", "DELETE", "url", "/groups/g1")))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        // the GET is resent, the DELETE is not
        assertThat(output.getResponses().stream().map(r -> r.get("status")).toList(), contains(200, 503));
        wm.verify(postRequestedFor(urlPathEqualTo(BATCH)).withRequestBody(equalToJson("""
            {"requests":[{"id":"1","method":"GET","url":"/me"}]}""")));
    }

    @Test
    void retriesABatchOfReadsWhenGraphIsUnavailable() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("batch503").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1"))
            .willSetStateTo("ok"));
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("batch503").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"responses\":[%s]}".formatted(ok("1", "{}")))));

        var output = withWireMock(batch(List.of(Map.of("url", "/me"))).build()).run(runContext());

        assertThat(output.getSuccessCount(), is(1));
        wm.verify(2, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void neverRetriesABatchWithWritesWhenGraphIsUnavailable() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1")));

        var task = withWireMock(batch(List.of(Map.of("url", "/me"), Map.of("method", "DELETE", "url", "/groups/g1"))).build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(503));
        wm.verify(1, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void neverResendsADependentAloneWhenTheWholeBatchFailed() throws Exception {
        // the POST is not resent on a 503 by default: the GET depending on it must not be resent alone either
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1")));

        var output = withWireMock(batch(List.of(
            Map.of("id", "a", "method", "POST", "url", "/groups", "body", Map.of("displayName", "G")),
            Map.of("id", "b", "url", "/groups/g1", "dependsOn", List.of("a"))
        )).failOnError(Property.ofValue(false)).build()).run(runContext());

        assertThat(output.getResponses().stream().map(r -> r.get("status")).toList(), contains(503, 503));
        wm.verify(1, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void stopsSendingAfterAFatalBatchError() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/json")
            .withBody("{\"error\":{\"code\":\"Authorization_RequestDenied\"}}")));
        var requests = new ArrayList<Map<String, Object>>();
        IntStream.rangeClosed(1, 30).forEach(i -> requests.add(Map.of("method", "DELETE", "url", "/groups/g%d".formatted(i))));

        var task = withWireMock(batch(requests).batchSize(Property.ofValue(1)).build());
        assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        // the queued batches are cancelled: at most the one already started by the worker is sent
        assertThat(wm.findAll(postRequestedFor(urlPathEqualTo(BATCH))).size(), lessThanOrEqualTo(2));
    }

    @Test
    void stopsSendingAfterAFailedRequest() throws Exception {
        echoBatch(403);
        var requests = new ArrayList<Map<String, Object>>();
        IntStream.rangeClosed(1, 30).forEach(i -> requests.add(Map.of("method", "DELETE", "url", "/groups/g%d".formatted(i))));

        var task = withWireMock(batch(requests).batchSize(Property.ofValue(1)).build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("remaining requests were not sent"));
        assertThat(wm.findAll(postRequestedFor(urlPathEqualTo(BATCH))).size(), lessThanOrEqualTo(2));
    }

    @Test
    void nextPageConnectionResetIsReportedWhenFailOnErrorIsFalse() throws Exception {
        stubFirstPage("t1", "[{\"userId\":\"u1\"}]", membersPage("p2"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).withQueryParam("$skiptoken", equalTo("p2"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        var output = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members")))
            .failOnError(Property.ofValue(false))
            .build()).run(runContext());

        var response = output.getResponses().getFirst();
        assertThat(response.get("status"), is(502));
        assertThat(((Map<?, ?>) ((Map<?, ?>) response.get("body")).get("error")).get("code"), is("nextPageFailed"));
    }

    @Test
    void windowsNeverSplitADependencyGroup() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        var items = BatchPlan.toItems(api, ApiVersion.V1_0, List.of(
            Map.of("id", "a", "url", "/a"),
            Map.of("id", "b", "url", "/b"),
            Map.of("id", "c", "url", "/c", "dependsOn", "a"),
            Map.of("id", "d", "url", "/d"),
            Map.of("id", "e", "url", "/e")
        ));

        var windows = BatchPlan.windows(items, BatchPlan.dependencyGroups(items, 20), 2);

        // 'a' and 'c' are linked: the first window cannot end before 'c'
        assertThat(windows.stream().map(w -> w.items().stream().map(BatchItem::id).toList()).toList(),
            contains(List.of("a", "b", "c"), List.of("d", "e")));
        assertThat(windows.getFirst().groups().stream().map(g -> g.stream().map(BatchItem::id).toList()).toList(),
            contains(List.of("a", "c"), List.of("b")));
    }

    @Test
    void streamsManyRequestsToStorageWindowByWindow() throws Exception {
        echoBatch(200);
        var runContext = runContext();
        var count = Batch.DEFAULT_WINDOW_SIZE * 2 + 500;
        var file = runContext.workingDir().createTempFile(".ion").toFile();
        try (var writer = AbstractGraphApiTask.ionWriter(file)) {
            AbstractGraphApiTask.appendIon(writer, IntStream.rangeClosed(1, count).mapToObj(i -> Map.of("user", "u" + i)).toList());
        }

        var output = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(runContext.storage().putFile(file).toString())
            .requestTemplate(template(Map.of("id", "{{ row.user }}", "url", "/users/{{ row.user }}")))
            .concurrency(Property.ofValue(4))
            .fetchType(Property.ofValue(FetchType.STORE))
            .build()).run(runContext);

        assertThat(output.getCount(), is(count));
        assertThat(output.getSuccessCount(), is(count));
        assertThat(output.getResponses(), nullValue());
        wm.verify(count / 20, postRequestedFor(urlPathEqualTo(BATCH)));
        var stored = readIon(runContext, output.getUri());
        assertThat(stored, hasSize(count));
        // the order of the requests is kept across windows
        assertThat(stored.stream().map(r -> r.get("url")).toList(),
            is(IntStream.rangeClosed(1, count).mapToObj(i -> "/users/u" + i).toList()));
    }

    @Test
    void resendsServiceUnavailableWithTransientErrors() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("503").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(okJson("{\"responses\":[{\"id\":\"1\",\"status\":503,\"headers\":{\"Retry-After\":\"1\"}},%s]}".formatted(ok("2", "{}"))))
            .willSetStateTo("ok"));
        wm.stubFor(post(urlPathEqualTo(BATCH)).inScenario("503").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"responses\":[%s]}".formatted(ok("1", "{}")))));

        var output = withWireMock(batch(List.of(Map.of("url", "/a"), Map.of("url", "/b")))
            .retryMode(Property.ofValue(RetryMode.TRANSIENT_ERRORS))
            .build()).run(runContext());

        assertThat(output.getSuccessCount(), is(2));
        wm.verify(2, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void wholeBatchFailureIsReportedWhenFailOnErrorIsFalse() throws Exception {
        // the first batch succeeds, the next ones are rejected as a whole
        wm.stubFor(post(urlPathEqualTo(BATCH)).withRequestBody(matchingJsonPath("$.requests[0].id", equalTo("r1")))
            .willReturn(okJson("{\"responses\":[%s]}".formatted(ok("r1", "{}")))));
        wm.stubFor(post(urlPathEqualTo(BATCH)).withRequestBody(matchingJsonPath("$.requests[0].id", matching("r[23]")))
            .willReturn(aResponse().withStatus(400).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"BadRequest\",\"message\":\"Invalid batch payload\"}}")));

        var output = withWireMock(batch(getRequests(3)).batchSize(Property.ofValue(1)).failOnError(Property.ofValue(false)).build()).run(runContext());

        assertThat(output.getSuccessCount(), is(1));
        assertThat(output.getErrorCount(), is(2));
        var rejected = output.getResponses().get(1);
        assertThat(rejected.get("status"), is(400));
        assertThat(rejected.get("body").toString(), allOf(containsString("batchFailed"), containsString("Invalid batch payload")));
    }

    @Test
    void encodesGuestUserPrincipalNames() throws Exception {
        echoBatch(200);

        var output = withWireMock(batch(List.of(Map.of("url", "/users/jane_contoso.com#EXT#@tenant.onmicrosoft.com"))).build()).run(runContext());

        assertThat(output.getResponses().getFirst().get("url"), is("/users/jane_contoso.com%23EXT%23@tenant.onmicrosoft.com"));
    }

    @Test
    void stripsTheVersionMatchingTheBatchAndRejectsTheOther() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);
        assertThat(BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("url", "/v1.0/me"))).getFirst().url(), is("/me"));
        assertThat(BatchPlan.toItems(api, ApiVersion.BETA, List.of(Map.of("url", "%s/beta/me".formatted(wm.baseUrl())))).getFirst().url(), is("/me"));

        var e = assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("url", "/beta/me"))));
        assertThat(e.getMessage(), containsString("apiVersion: BETA"));
    }

    @Test
    void rejectsUnsupportedMethodsAndNonJsonBodies() {
        var api = new GraphApiClient(wireMockClient(), RetryMode.THROTTLING_ONLY);

        var method = assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("id", "x", "method", "HEAD", "url", "/me"))));
        assertThat(method.getMessage(), allOf(containsString("'x'"), containsString("HEAD")));

        var body = assertThrows(IllegalArgumentException.class, () -> BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("method", "POST", "url", "/a", "body", "not json"))));
        assertThat(body.getMessage(), containsString("not valid JSON"));

        // with an explicit content type, the body is sent as given (e.g. base64)
        var item = BatchPlan.toItems(api, ApiVersion.V1_0, List.of(Map.of("method", "PUT", "url", "/a", "body", "aGVsbG8=", "headers", Map.of("Content-Type", "text/plain")))).getFirst();
        assertThat(item.body(), is("aGVsbG8="));
    }

    @Test
    void fetchesTheNextPagesOfSeveralCollectionsInParallel() throws Exception {
        wm.stubFor(post(urlPathEqualTo(BATCH)).willReturn(okJson("{\"responses\":[%s,%s]}".formatted(
            ok("t1", "{\"value\":[{\"id\":\"a\"}],\"@odata.nextLink\":\"%s%s/teams/t1/members?$skiptoken=x\"}".formatted(wm.baseUrl(), GRAPH)),
            ok("t2", "{\"value\":[{\"id\":\"c\"}],\"@odata.nextLink\":\"%s%s/teams/t2/members?$skiptoken=x\"}".formatted(wm.baseUrl(), GRAPH))))));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t1/members")).willReturn(okJson("{\"value\":[{\"id\":\"b\"}]}")));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams/t2/members")).willReturn(okJson("{\"value\":[{\"id\":\"d\"}]}")));

        var output = withWireMock(batch(List.of(Map.of("id", "t1", "url", "/teams/t1/members"), Map.of("id", "t2", "url", "/teams/t2/members")))
            .concurrency(Property.ofValue(2))
            .build()).run(runContext());

        assertThat(output.getResponses().stream()
                .map(r -> ((List<?>) ((Map<?, ?>) r.get("body")).get("value")).stream().map(v -> ((Map<?, ?>) v).get("id")).toList())
                .toList(),
            contains(List.of("a", "b"), List.of("c", "d")));
    }

    @Test
    void invalidStreamedRequestFailsWithAClearMessage() throws Exception {
        var task = withWireMock(Batch.builder().id(IdUtils.create()).type(Batch.class.getName())
            .from(List.of(Map.of("user", "u1"), Map.of("user", "u1")))
            .requestTemplate(template(Map.of("id", "{{ row.user }}", "url", "/users/{{ row.user }}")))
            .build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("Duplicate request id 'u1'"));
        wm.verify(0, postRequestedFor(urlPathEqualTo(BATCH)));
    }

    @Test
    void windowSizeControlsWhenResponsesAreWrittenOut() throws Exception {
        echoBatch(200);
        var runContext = runContext();

        var output = withWireMock(batch(getRequests(45))
            .windowSize(Property.ofValue(10))
            .fetchType(Property.ofValue(FetchType.STORE))
            .build()).run(runContext);

        assertThat(output.getCount(), is(45));
        // 5 windows (10, 10, 10, 10, 5): one $batch call each, the windows being sent one after the other
        wm.verify(5, postRequestedFor(urlPathEqualTo(BATCH)));
        var stored = readIon(runContext, output.getUri());
        assertThat(stored, hasSize(45));
        assertThat(stored.getLast().get("id"), is("r45"));
    }
}
