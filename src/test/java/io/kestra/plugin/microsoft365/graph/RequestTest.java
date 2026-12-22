package io.kestra.plugin.microsoft365.graph;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.serializers.YamlParser;
import jakarta.inject.Inject;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.utils.IdUtils;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class RequestTest extends AbstractGraphApiTest {

    @Inject
    private ModelValidator modelValidator;

    @Test
    void flowUsingEveryPropertyIsValid() {
        var flow = YamlParser.parse("""
            id: graph_request
            namespace: io.kestra.tests
            inputs:
              - id: year
                type: INT
                defaults: 2026
            tasks:
              - id: request
                type: io.kestra.plugin.microsoft365.graph.Request
                tenantId: "{{ secret('TENANT') }}"
                clientId: "{{ secret('CLIENT') }}"
                clientSecret: "{{ secret('SECRET') }}"
                apiVersion: BETA
                method: PATCH
                path: "/teams/{{ inputs.year }}"
                queryParameters:
                  $filter: >-
                    startsWith(displayName,'IUTA-') and endsWith(displayName,'_AA{{ inputs.year | string | slice(2, 4) }}')
                  $select: id,displayName
                  $count: true
                  $top: 999
                headers:
                  ConsistencyLevel: eventual
                body:
                  displayName: "{{ inputs.year }}"
                fetchAllPages: false
                maxItems: 10
                retryMode: THROTTLING_ONLY
                fetchType: STORE
            """, Flow.class);

        assertThat(modelValidator.isValid(flow).map(Throwable::getMessage).orElse(null), nullValue());
    }

    @Test
    void exposesTheHeadersOfAnAcceptedResponse() throws Exception {
        // e.g. a team creation: no body, the operation to follow is in Location and the new team in Content-Location
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/teams")).willReturn(aResponse().withStatus(202)
            .withHeader("Location", "/teams('t1')/operations('op1')")
            .withHeader("Content-Location", "/teams('t1')")));

        var output = withWireMock(request("/teams")
            .method(Property.ofValue(HttpMethodType.POST))
            .body(Property.ofValue(Map.of("displayName", "T")))
            .build()).run(runContext());

        assertThat(output.getCount(), is(0));
        assertThat(output.getHeaders().get("location"), contains("/teams('t1')/operations('op1')"));
        assertThat(output.getHeaders().get("content-location"), contains("/teams('t1')"));
    }

    private static Request.RequestBuilder<?, ?> request(String path) {
        return Request.builder().id(IdUtils.create()).type(Request.class.getName()).path(Property.ofValue(path));
    }

    @Test
    void followsAllPagesAndEncodesQueryParameters() throws Exception {
        var nextLink = "%s%s/users?$skiptoken=page2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .withQueryParam("$skiptoken", equalTo("page2"))
            .atPriority(1)
            .willReturn(okJson("{\"value\":[{\"id\":\"3\"}]}")));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .withQueryParam("$filter", equalTo("accountEnabled eq true"))
            .withHeader("ConsistencyLevel", equalTo("eventual"))
            .atPriority(2)
            .willReturn(okJson("{\"@odata.context\":\"ctx\",\"@odata.count\":3,\"value\":[{\"id\":\"1\"},{\"id\":\"2\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("/users")
            .queryParameters(Property.ofValue(Map.of("$filter", "accountEnabled eq true", "$count", true)))
            .headers(Property.ofValue(Map.of("ConsistencyLevel", "eventual")))
            .build()).run(runContext());

        assertThat(output.getCount(), is(3));
        assertThat(output.getTotalCount(), is(3L));
        assertThat(output.getContext(), is("ctx"));
        assertThat(output.getNextLink(), nullValue());
        assertThat(output.getRows().stream().map(r -> ((Map<?, ?>) r).get("id")).toList(), contains("1", "2", "3"));
        wm.verify(2, getRequestedFor(urlPathEqualTo(GRAPH + "/users")));
        // spaces are sent as %20, not as '+'
        wm.verify(getRequestedFor(urlPathEqualTo(GRAPH + "/users"))
            .withQueryParam("$count", equalTo("true"))
            .withQueryParam("$filter", equalTo("accountEnabled eq true")));
        wm.verify(getRequestedFor(urlMatching(".*accountEnabled%20eq%20true.*")));
    }

    @Test
    void stopsAtMaxItemsAndExposesNextLink() throws Exception {
        var nextLink = "%s%s/groups?$skiptoken=page2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/groups"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"},{\"id\":\"2\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("groups").maxItems(Property.ofValue(2)).build()).run(runContext());

        assertThat(output.getCount(), is(2));
        assertThat(output.getNextLink(), is(nextLink));
        wm.verify(1, getRequestedFor(urlPathEqualTo(GRAPH + "/groups")));
    }

    @Test
    void firstPageOnly() throws Exception {
        var nextLink = "%s%s/groups?$skiptoken=page2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/groups"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("/groups").fetchAllPages(Property.ofValue(false)).build()).run(runContext());

        assertThat(output.getCount(), is(1));
        assertThat(output.getNextLink(), is(nextLink));
    }

    @Test
    void storesCollectionAsIon() throws Exception {
        var nextLink = "%s%s/users?$skiptoken=page2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .withQueryParam("$skiptoken", equalTo("page2"))
            .atPriority(1)
            .willReturn(okJson("{\"value\":[{\"id\":\"2\"}]}")));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .atPriority(2)
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));
        var runContext = runContext();

        var output = withWireMock(request("/users").fetchType(Property.ofValue(FetchType.STORE)).build()).run(runContext);

        assertThat(output.getCount(), is(2));
        assertThat(output.getRows(), nullValue());
        assertThat(readIon(runContext, output.getUri()).stream().map(r -> r.get("id")).toList(), contains("1", "2"));
    }

    @Test
    void singleObjectFetchOne() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/u1"))
            .willReturn(okJson("{\"@odata.context\":\"ctx\",\"id\":\"u1\",\"displayName\":\"Alice\",\"value\":\"not a collection\"}")));

        var output = withWireMock(request("/users/u1").fetchType(Property.ofValue(FetchType.FETCH_ONE)).build()).run(runContext());

        assertThat(output.getCount(), is(1));
        assertThat(((Map<?, ?>) output.getRow()).get("displayName"), is("Alice"));
        assertThat(output.getContext(), is("ctx"));
    }

    @Test
    void patchSendsJsonBodyAndHandlesNoContent() throws Exception {
        wm.stubFor(patch(urlPathEqualTo(GRAPH + "/users/u1")).willReturn(noContent()));

        var output = withWireMock(request("/users/u1")
            .method(Property.ofValue(HttpMethodType.PATCH))
            .body(Property.ofValue(Map.of("department", "IT")))
            .build()).run(runContext());

        assertThat(output.getCount(), is(0));
        wm.verify(patchRequestedFor(urlPathEqualTo(GRAPH + "/users/u1"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("{\"department\":\"IT\"}")));
    }

    @Test
    void betaVersion() throws Exception {
        wm.stubFor(get(urlPathEqualTo("/beta/me")).willReturn(okJson("{\"id\":\"me\"}")));

        var output = withWireMock(request("/me").apiVersion(Property.ofValue(ApiVersion.BETA)).build()).run(runContext());

        assertThat(output.getRows(), hasSize(1));
        wm.verify(getRequestedFor(urlPathEqualTo("/beta/me")));
    }

    @Test
    void nonJsonContentIsStored() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/me/photo/$value"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "image/jpeg").withBody(new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2})));
        var runContext = runContext();

        var output = withWireMock(request("/me/photo/$value").build()).run(runContext);

        assertThat(output.getUri(), notNullValue());
        try (var in = runContext.storage().getFile(output.getUri())) {
            assertThat(in.readAllBytes().length, is(4));
        }
    }

    @Test
    void errorHasActionableMessage() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/unknown"))
            .willReturn(aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"Request_ResourceNotFound\",\"message\":\"Resource 'unknown' does not exist\"}}")));

        var task = withWireMock(request("/users/unknown").build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(404));
        assertThat(e.getMessage(), containsString("Request_ResourceNotFound"));
    }

    @Test
    void rejectsMaxItemsBelowOne() throws Exception {
        var task = withWireMock(request("/users").maxItems(Property.ofValue(0)).build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("maxItems"));
        wm.verify(0, getRequestedFor(anyUrl()));
    }

    @Test
    void rendersPathQueryParametersHeadersAndBody() throws Exception {
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/teams/t-26/members")).willReturn(okJson("{\"id\":\"m1\"}")));
        var runContext = runContextFactory.of(Map.of("inputs", Map.of("year", 2026, "team", "t-26", "user", "u1")));

        // built from YAML like in a flow: Property.ofValue() would keep the expressions as literal values
        var task = io.kestra.core.serializers.JacksonMapper.ofYaml().readValue("""
            id: add_member
            type: io.kestra.plugin.microsoft365.graph.Request
            method: POST
            path: "/teams/{{ inputs.team }}/members"
            queryParameters:
              $filter: >-
                endsWith(displayName,'_AA{{ inputs.year | string | slice(2, 4) }}')
            headers:
              X-Year: "{{ inputs.year }}"
            body:
              roles: []
              user@odata.bind: "https://graph.microsoft.com/v1.0/users('{{ inputs.user }}')"
            """, Request.class);

        var output = withWireMock(task).run(runContext);

        assertThat(((Map<?, ?>) output.getRows().getFirst()).get("id"), is("m1"));
        wm.verify(postRequestedFor(urlPathEqualTo(GRAPH + "/teams/t-26/members"))
            .withQueryParam("$filter", equalTo("endsWith(displayName,'_AA26')"))
            .withHeader("X-Year", equalTo("2026"))
            .withRequestBody(equalToJson("{\"roles\":[],\"user@odata.bind\":\"https://graph.microsoft.com/v1.0/users('u1')\"}")));
    }

    @Test
    void retriesThrottledRequestThroughTheSdk() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).inScenario("throttle").whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
            .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "1"))
            .willSetStateTo("ok"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).inScenario("throttle").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}]}")));

        var output = withWireMock(request("/users").build()).run(runContext());

        assertThat(output.getCount(), is(1));
        wm.verify(2, getRequestedFor(urlPathEqualTo(GRAPH + "/users")));
    }

    @Test
    void unauthorizedPointsToTheCredentials() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).willReturn(aResponse().withStatus(401).withHeader("Content-Type", "application/json")
            .withBody("{\"error\":{\"code\":\"InvalidAuthenticationToken\",\"message\":\"Access token is empty.\"}}")));

        var task = withWireMock(request("/users").build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(401));
        assertThat(e.getMessage(), allOf(containsString("tenantId"), containsString("InvalidAuthenticationToken")));
    }

    @Test
    void storesAnEmptyCollection() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/teams")).willReturn(okJson("{\"@odata.count\":0,\"value\":[]}")));
        var runContext = runContext();

        var output = withWireMock(request("/teams").fetchType(Property.ofValue(FetchType.STORE)).build()).run(runContext);

        assertThat(output.getCount(), is(0));
        assertThat(output.getTotalCount(), is(0L));
        try (var in = runContext.storage().getFile(output.getUri())) {
            assertThat(in.readAllBytes().length, is(0));
        }
    }

    @Test
    void fetchOneOnCollectionReturnsTheFirstItem() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).willReturn(okJson("{\"value\":[{\"id\":\"1\"},{\"id\":\"2\"}]}")));

        var output = withWireMock(request("/users").fetchType(Property.ofValue(FetchType.FETCH_ONE)).build()).run(runContext());

        assertThat(((Map<?, ?>) output.getRow()).get("id"), is("1"));
        assertThat(output.getRows(), nullValue());
    }

    @Test
    void collectionDetection() {
        assertThat(Request.isCollection(Map.of("value", List.of(), "@odata.context", "x")), is(true));
        assertThat(Request.isCollection(Map.of("value", List.of(), "id", "x")), is(false));
        assertThat(Request.isCollection(Map.of("value", "x")), is(false));
    }

    @Test
    void dropsNextLinkWhenMaxItemsCutsAPage() throws Exception {
        var nextLink = "%s%s/groups?$skiptoken=page2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/groups"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"},{\"id\":\"2\"},{\"id\":\"3\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("/groups").maxItems(Property.ofValue(2)).build()).run(runContext());

        assertThat(output.getCount(), is(2));
        // resuming from the next link would skip item 3
        assertThat(output.getNextLink(), nullValue());
    }

    @Test
    void exposesTheDeltaLink() throws Exception {
        var deltaLink = "%s%s/users/delta?$deltatoken=d1".formatted(wm.baseUrl(), GRAPH);
        var nextLink = "%s%s/users/delta?$skiptoken=s1".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/delta")).withQueryParam("$skiptoken", equalTo("s1")).atPriority(1)
            .willReturn(okJson("{\"value\":[{\"id\":\"2\"}],\"@odata.deltaLink\":\"%s\"}".formatted(deltaLink))));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/delta")).atPriority(2)
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("/users/delta").build()).run(runContext());

        assertThat(output.getCount(), is(2));
        assertThat(output.getDeltaLink(), is(deltaLink));
        assertThat(output.getNextLink(), nullValue());
    }

    @Test
    void followsNextLinksWithGetAndWithoutTheBody() throws Exception {
        var nextLink = "%s%s/directoryObjects/getByIds?$skiptoken=p2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/directoryObjects/getByIds"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/directoryObjects/getByIds"))
            .willReturn(okJson("{\"value\":[{\"id\":\"2\"}]}")));

        var output = withWireMock(request("/directoryObjects/getByIds")
            .method(Property.ofValue(HttpMethodType.POST))
            .body(Property.ofValue(Map.of("ids", List.of("1", "2"))))
            .build()).run(runContext());

        assertThat(output.getCount(), is(2));
        wm.verify(1, postRequestedFor(urlPathEqualTo(GRAPH + "/directoryObjects/getByIds")));
        wm.verify(getRequestedFor(urlPathEqualTo(GRAPH + "/directoryObjects/getByIds"))
            .withoutHeader("Content-Type")
            .withRequestBody(absent()));
    }

    @Test
    void neverFollowsANextLinkOutsideOfGraph() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .willReturn(okJson("{\"value\":[],\"@odata.nextLink\":\"https://evil.example.com/v1.0/users?$skiptoken=p2\"}")));

        var task = withWireMock(request("/users").build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("does not target"));
    }

    @Test
    void rejectsAnAbsolutePathOutsideOfGraph() throws Exception {
        var task = withWireMock(request("https://evil.example.com/v1.0/users").build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("must target"));
        wm.verify(0, getRequestedFor(anyUrl()));
    }

    @Test
    void encodesGuestUserPrincipalNames() throws Exception {
        wm.stubFor(get(urlEqualTo(GRAPH + "/users/jane_contoso.com%23EXT%23@tenant.onmicrosoft.com")).willReturn(okJson("{\"id\":\"g1\"}")));

        var output = withWireMock(request("/users/jane_contoso.com#EXT#@tenant.onmicrosoft.com").build()).run(runContext());

        assertThat(((Map<?, ?>) output.getRows().getFirst()).get("id"), is("g1"));
        wm.verify(getRequestedFor(urlEqualTo(GRAPH + "/users/jane_contoso.com%23EXT%23@tenant.onmicrosoft.com")));
    }

    @Test
    void doesNotRetryServiceUnavailableByDefault() throws Exception {
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/groups")).willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1")));

        var task = withWireMock(request("/groups").method(Property.ofValue(HttpMethodType.POST)).body(Property.ofValue(Map.of("displayName", "G"))).build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getStatusCode(), is(503));
        assertThat(e.getMessage(), containsString("retryMode: TRANSIENT_ERRORS"));
        // a POST that may have run is never sent twice
        wm.verify(1, postRequestedFor(urlPathEqualTo(GRAPH + "/groups")));
    }

    @Test
    void retriesServiceUnavailableWithTransientErrors() throws Exception {
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/groups")).inScenario("503").whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
            .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1"))
            .willSetStateTo("ok"));
        wm.stubFor(post(urlPathEqualTo(GRAPH + "/groups")).inScenario("503").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"id\":\"g1\"}")));

        var output = withWireMock(request("/groups")
            .method(Property.ofValue(HttpMethodType.POST))
            .body(Property.ofValue(Map.of("displayName", "G")))
            .retryMode(Property.ofValue(RetryMode.TRANSIENT_ERRORS))
            .build()).run(runContext());

        assertThat(((Map<?, ?>) output.getRows().getFirst()).get("id"), is("g1"));
        // the body is sent again on the retry
        wm.verify(2, postRequestedFor(urlPathEqualTo(GRAPH + "/groups")).withRequestBody(equalToJson("{\"displayName\":\"G\"}")));
    }

    @Test
    void storesAJsonLookingBinaryAsAFile() throws Exception {
        // starts with '{' but is not JSON: kept as a file
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/drives/d/items/i/content"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/octet-stream").withBody("{not json")));
        var runContext = runContext();

        var output = withWireMock(request("/drives/d/items/i/content").build()).run(runContext);

        try (var in = runContext.storage().getFile(output.getUri())) {
            assertThat(new String(in.readAllBytes()), is("{not json"));
        }
    }

    @Test
    void quotesInRenderedBodyValuesAreEscaped() throws Exception {
        wm.stubFor(patch(urlPathEqualTo(GRAPH + "/users/u1")).willReturn(aResponse().withStatus(204)));
        var runContext = runContextFactory.of(Map.of("inputs", Map.of("title", "Head of \"Ops\"\",\"accountEnabled\":\"false")));

        var task = io.kestra.core.serializers.JacksonMapper.ofYaml().readValue("""
            id: update
            type: io.kestra.plugin.microsoft365.graph.Request
            method: PATCH
            path: /users/u1
            body:
              jobTitle: "{{ inputs.title }}"
            """, Request.class);
        withWireMock(task).run(runContext);

        // the value stays one string: it can neither break the JSON nor add a field
        wm.verify(patchRequestedFor(urlPathEqualTo(GRAPH + "/users/u1"))
            .withRequestBody(equalToJson("{\"jobTitle\":\"Head of \\\"Ops\\\"\\\",\\\"accountEnabled\\\":\\\"false\"}")));
    }

    @Test
    void dropsTheDeltaLinkWhenMaxItemsCutsTheLastPage() throws Exception {
        var deltaLink = "%s%s/users/delta?$deltatoken=d1".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/delta"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"},{\"id\":\"2\"},{\"id\":\"3\"},{\"id\":\"4\"},{\"id\":\"5\"}],\"@odata.deltaLink\":\"%s\"}".formatted(deltaLink))));

        var output = withWireMock(request("/users/delta").maxItems(Property.ofValue(3)).build()).run(runContext());

        assertThat(output.getCount(), is(3));
        // the next run would never see items 4 and 5
        assertThat(output.getDeltaLink(), nullValue());
    }

    @Test
    void keepsTheDeltaLinkWhenMaxItemsIsReachedExactly() throws Exception {
        var deltaLink = "%s%s/users/delta?$deltatoken=d1".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users/delta"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"},{\"id\":\"2\"}],\"@odata.deltaLink\":\"%s\"}".formatted(deltaLink))));

        var output = withWireMock(request("/users/delta").maxItems(Property.ofValue(2)).build()).run(runContext());

        assertThat(output.getDeltaLink(), is(deltaLink));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "application/json | ''",
        "text/html        | <html>Bad gateway</html>",
        "application/json | {\"id\":\"x\"}",
    })
    void failsOnANextPageThatIsNotACollection(String contentType, String body) throws Exception {
        var nextLink = "%s%s/users?$skiptoken=p2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).withQueryParam("$skiptoken", equalTo("p2")).atPriority(1)
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", contentType).withBody(body)));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).atPriority(2)
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var task = withWireMock(request("/users").build());
        var e = assertThrows(IllegalStateException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("not a collection page"));
    }

    @Test
    void fetchOneReadsOnlyTheFirstPage() throws Exception {
        var nextLink = "%s%s/users?$skiptoken=p2".formatted(wm.baseUrl(), GRAPH);
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users"))
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}],\"@odata.nextLink\":\"%s\"}".formatted(nextLink))));

        var output = withWireMock(request("/users").fetchType(Property.ofValue(FetchType.FETCH_ONE)).build()).run(runContext());

        assertThat(((Map<?, ?>) output.getRow()).get("id"), is("1"));
        wm.verify(1, getRequestedFor(urlPathEqualTo(GRAPH + "/users")));
    }

    @Test
    void storesAJsonLinesResponseAsAFile() throws Exception {
        var lines = "{\"id\":\"1\"}\n{\"id\":\"2\"}\n{\"id\":\"3\"}\n";
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/reports/export"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/x-ndjson").withBody(lines)));
        var runContext = runContext();

        var output = withWireMock(request("/reports/export").build()).run(runContext);

        // not truncated to its first line
        assertThat(output.getRows(), nullValue());
        try (var in = runContext.storage().getFile(output.getUri())) {
            assertThat(new String(in.readAllBytes()), is(lines));
        }
    }

    @Test
    void connectionResetIsAGraphRequestException() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        var task = withWireMock(request("/users").build());
        var e = assertThrows(GraphRequestException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("could not be reached"));
    }

    @Test
    void aLiteralPercentSignPointsToItsEncoding() throws Exception {
        var task = withWireMock(request("/me/drive/root:/50% off.txt").build());

        var e = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));

        assertThat(e.getMessage(), containsString("%25"));
    }

    @Test
    void retriesUnavailableReadsByDefault() throws Exception {
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).inScenario("get503").whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
            .willReturn(aResponse().withStatus(503).withHeader("Retry-After", "1"))
            .willSetStateTo("ok"));
        wm.stubFor(get(urlPathEqualTo(GRAPH + "/users")).inScenario("get503").whenScenarioStateIs("ok")
            .willReturn(okJson("{\"value\":[{\"id\":\"1\"}]}")));

        var output = withWireMock(request("/users").build()).run(runContext());

        assertThat(output.getCount(), is(1));
        wm.verify(2, getRequestedFor(urlPathEqualTo(GRAPH + "/users")));
    }
}
