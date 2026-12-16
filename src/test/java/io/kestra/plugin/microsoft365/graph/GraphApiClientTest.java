package io.kestra.plugin.microsoft365.graph;

import com.microsoft.graph.models.odataerrors.MainError;
import com.microsoft.graph.models.odataerrors.ODataError;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import com.microsoft.kiota.ApiException;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Pure unit tests of the URL building, JSON helpers and error messages (no Kestra context, no HTTP). */
class GraphApiClientTest {
    private static final String ROOT = "https://graph.microsoft.com";

    private static GraphApiClient client(String baseUrl) {
        var graph = new GraphServiceClient(new AnonymousAuthenticationProvider());
        graph.getRequestAdapter().setBaseUrl(baseUrl);
        return new GraphApiClient(graph, RetryMode.THROTTLING_ONLY);
    }

    private static GraphApiClient client() {
        return client(ROOT + "/v1.0");
    }

    @ParameterizedTest
    @CsvSource({
        "https://graph.microsoft.com/v1.0",
        "https://graph.microsoft.com/v1.0/",
        "https://graph.microsoft.com/beta",
        "https://graph.microsoft.com",
    })
    void rootIgnoresTheVersionOfTheBaseUrl(String baseUrl) {
        assertThat(client(baseUrl).root(), is(ROOT));
    }

    @Test
    void buildsUrlsForBothVersions() {
        var api = client();
        assertThat(api.url(ApiVersion.V1_0, "/users", null), is(ROOT + "/v1.0/users"));
        assertThat(api.url(ApiVersion.V1_0, "users", Map.of()), is(ROOT + "/v1.0/users"));
        assertThat(api.url(ApiVersion.BETA, "//me", null), is(ROOT + "/beta/me"));
        assertThat(api.url(ApiVersion.V1_0, "$batch", null), is(ROOT + "/v1.0/$batch"));
    }

    @Test
    void absoluteUrlsAreKeptAsIs() {
        var nextLink = ROOT + "/v1.0/users?$skiptoken=abc";
        assertThat(client().url(ApiVersion.BETA, nextLink, null), is(nextLink));
    }

    @Test
    void rejectsAbsoluteUrlsOnAnotherHost() {
        var e = assertThrows(IllegalArgumentException.class, () -> client().url(ApiVersion.V1_0, "https://evil.example.com/v1.0/users", null));
        assertThat(e.getMessage(), containsString("must target " + ROOT));
        assertThrows(IllegalArgumentException.class, () -> client().url(ApiVersion.V1_0, "https://graph.microsoft.com.evil.example.com/v1.0/users", null));
    }

    @Test
    void encodesCharactersThatAreNotValidInAUrl() {
        assertThat(client().url(ApiVersion.V1_0, "/users/jane_contoso.com#EXT#@tenant.onmicrosoft.com", null),
            is(ROOT + "/v1.0/users/jane_contoso.com%23EXT%23@tenant.onmicrosoft.com"));
        assertThat(client().url(ApiVersion.V1_0, "/users?$filter=startswith(displayName,'a b')", null),
            is(ROOT + "/v1.0/users?$filter=startswith(displayName,'a%20b')"));
        // already encoded sequences are kept
        assertThat(GraphApiClient.encodePath("/users/a%23b"), is("/users/a%23b"));
    }

    @Test
    void stripsAVersionMatchingTheApiVersion() {
        assertThat(client().url(ApiVersion.V1_0, "/v1.0/users", null), is(ROOT + "/v1.0/users"));
        assertThat(client().url(ApiVersion.BETA, "beta", null), is(ROOT + "/beta/"));
        // a path that only starts like a version is kept
        assertThat(client().url(ApiVersion.V1_0, "/betaFeatures", null), is(ROOT + "/v1.0/betaFeatures"));

        var e = assertThrows(IllegalArgumentException.class, () -> client().url(ApiVersion.V1_0, "/beta/users", null));
        assertThat(e.getMessage(), containsString("apiVersion: BETA"));
    }

    @Test
    void encodesODataQueryParameters() {
        var query = new LinkedHashMap<String, String>();
        query.put("$filter", "startsWith(displayName,'IUTA-') and mail eq 'a+b@x.fr'");
        query.put("$select", "id,displayName");
        query.put("$search", "\"displayName:R&D\"");

        var url = client().url(ApiVersion.V1_0, "/groups?$count=true", query);

        assertThat(url, startsWith(ROOT + "/v1.0/groups?$count=true&"));
        // spaces as %20 (Graph reads '+' as a literal plus sign), and '+', '&', '"' escaped
        assertThat(url, containsString("%24filter=startsWith%28displayName%2C%27IUTA-%27%29%20and%20mail%20eq%20%27a%2Bb%40x.fr%27"));
        assertThat(url, containsString("%24select=id%2CdisplayName"));
        assertThat(url, containsString("%24search=%22displayName%3AR%26D%22"));
        assertThat(url, not(containsString("+")));
    }

    @Test
    void convertsUrlsForBatchRequests() {
        var api = client();
        assertThat(api.batchRelativeUrl(ApiVersion.V1_0, "users"), is("/users"));
        assertThat(api.batchRelativeUrl(ApiVersion.V1_0, "//users/a"), is("/users/a"));
        assertThat(api.batchRelativeUrl(ApiVersion.V1_0, ROOT + "/v1.0/users/a?$select=id"), is("/users/a?$select=id"));
        assertThat(api.batchRelativeUrl(ApiVersion.BETA, ROOT + "/beta/teams"), is("/teams"));
        // an absolute url of the other version cannot be sent in this batch
        assertThrows(IllegalArgumentException.class, () -> api.batchRelativeUrl(ApiVersion.V1_0, ROOT + "/beta/teams"));
    }

    @Test
    void rejectsBatchUrlsOnAnotherHost() {
        var api = client();
        assertThrows(IllegalArgumentException.class, () -> api.batchRelativeUrl(ApiVersion.V1_0, "https://evil.example.com/v1.0/users"));
        // same prefix but another host
        assertThrows(IllegalArgumentException.class, () -> api.batchRelativeUrl(ApiVersion.V1_0, "https://graph.microsoft.com.evil.example.com/v1.0/users"));
    }

    @Test
    void serializesBodies() throws Exception {
        assertThat(GraphApiClient.toJsonBytes(null), nullValue());
        assertThat(GraphApiClient.toJsonBytes("   "), nullValue());
        assertThat(new String(GraphApiClient.toJsonBytes("{\"a\":1}"), StandardCharsets.UTF_8), is("{\"a\":1}"));
        assertThat(new String(GraphApiClient.toJsonBytes(Map.of("roles", List.of())), StandardCharsets.UTF_8), is("{\"roles\":[]}"));
    }

    @Test
    void parsesOnlyJsonBodies() {
        assertThat(GraphApiClient.parseJson(null).isPresent(), is(false));
        assertThat(GraphApiClient.parseJson(new byte[]{(byte) 0xFF, (byte) 0xD8, 1}).isPresent(), is(false));
        assertThat(GraphApiClient.parseJson("{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8)).orElseThrow(), is(Map.of("id", "1")));
    }

    @Test
    void parsesFilesAsJsonOnlyWhenTheyLookLikeJson(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var json = dir.resolve("a.json");
        java.nio.file.Files.writeString(json, "\uFEFF  {\"id\":\"1\"}");
        assertThat(GraphApiClient.parseJsonFile(json.toFile()).orElseThrow(), is(Map.of("id", "1")));

        var binary = dir.resolve("a.bin");
        java.nio.file.Files.write(binary, new byte[]{(byte) 0xFF, (byte) 0xD8, '{'});
        assertThat(GraphApiClient.parseJsonFile(binary.toFile()).isPresent(), is(false));

        var truncated = dir.resolve("b.json");
        java.nio.file.Files.writeString(truncated, "{\"id\":");
        assertThat(GraphApiClient.parseJsonFile(truncated.toFile()).isPresent(), is(false));
    }

    @Test
    void readsHeadersCaseInsensitively() {
        Map<String, Object> headers = Map.of("retry-after", Set.of("7"), "Content-Type", List.of("application/json"), "Empty", "");
        assertThat(GraphApiClient.header(headers, "Retry-After").orElseThrow(), is("7"));
        assertThat(GraphApiClient.header(headers, "content-type").orElseThrow(), is("application/json"));
        assertThat(GraphApiClient.header(headers, "Empty").isPresent(), is(false));
        assertThat(GraphApiClient.header(null, "Retry-After").isPresent(), is(false));
    }

    @ParameterizedTest
    @CsvSource({
        "400, 'Check the path, query parameters and body'",
        "401, 'Check tenantId, clientId'",
        "403, admin consent",
        "404, Not found",
        "429, add a `retry` policy",
        "503, retryMode: TRANSIENT_ERRORS",
        "504, can safely run twice",
        "500, HTTP 500",
    })
    void errorMessagesAreActionable(int status, String expected) {
        // the status setter is protected: set it from an anonymous subclass, as the SDK does when parsing an error
        var error = new ODataError() {{
            setResponseStatusCode(status);
        }};
        var main = new MainError();
        main.setCode("SomeCode");
        main.setMessage("Some detail");
        error.setError(main);

        var e = GraphRequestException.of(error, "list users");

        assertThat(e.getStatusCode(), is(status));
        assertThat(e.getMessage(), containsString("list users"));
        assertThat(e.getMessage(), containsString(expected));
        assertThat(e.getMessage(), endsWith("SomeCode: Some detail"));
    }

    @Test
    void errorMessageWithoutODataDetail() {
        var error = new ApiException("connection reset") {{
            setResponseStatusCode(502);
        }};

        var e = GraphRequestException.of(error, "get a user");

        assertThat(e.getMessage(), allOf(containsString("HTTP 502"), containsString("connection reset")));
        assertThat(e.getCause(), sameInstance(error));
    }
}
