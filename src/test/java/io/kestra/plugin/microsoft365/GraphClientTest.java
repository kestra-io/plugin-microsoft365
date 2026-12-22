package io.kestra.plugin.microsoft365;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.core.authentication.AzureIdentityAuthenticationProvider;
import com.microsoft.graph.core.requests.GraphClientFactory;
import com.microsoft.kiota.HttpMethod;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import io.kestra.plugin.microsoft365.graph.ChatMessage;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GraphClientTest {
    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @RegisterExtension
    static WireMockExtension storageHost = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private static GraphClient client() {
        return new GraphClient(new AnonymousAuthenticationProvider(), wm.baseUrl() + "/v1.0", GraphClientFactory.create().build());
    }

    @Test
    void bearerTokenIsOnlySentToGraphHosts() throws Exception {
        var tokenRequests = new AtomicInteger();
        TokenCredential credential = request -> {
            tokenRequests.incrementAndGet();
            return Mono.just(new AccessToken("secret-token", OffsetDateTime.now().plusHours(1)));
        };
        wm.stubFor(get(anyUrl()).willReturn(okJson("{\"value\":[]}")));
        var client = ProxySupport.graphClient(credential, Optional.empty());

        // A next or delta link pointing somewhere else than Graph
        client.page(client.link(wm.baseUrl() + "/v1.0/next?$skiptoken=1"), DriveItem.class);

        wm.verify(getRequestedFor(urlPathEqualTo("/v1.0/next")).withoutHeader("Authorization"));
        assertThat(tokenRequests.get(), is(0));

        // The same provider does authenticate a Graph link
        var request = client.link("https://graph.microsoft.com/v1.0/me");
        new AzureIdentityAuthenticationProvider(credential, new String[0]).authenticateRequest(request, null);
        assertThat(request.headers.get("Authorization").iterator().next(), is("Bearer secret-token"));
    }

    @Test
    void redirectedDownloadDropsTheBearerToken() throws Exception {
        wm.stubFor(get(urlEqualTo("/v1.0/content")).willReturn(temporaryRedirect(storageHost.baseUrl() + "/blob")));
        storageHost.stubFor(get(urlEqualTo("/blob")).willReturn(ok("content")));
        var client = client();
        var request = client.request(HttpMethod.GET, "/content");
        request.headers.add("Authorization", "Bearer secret-token");

        try (var stream = client.stream(request)) {
            assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8), is("content"));
        }

        wm.verify(getRequestedFor(urlEqualTo("/v1.0/content")).withHeader("Authorization", equalTo("Bearer secret-token")));
        storageHost.verify(getRequestedFor(urlEqualTo("/blob")).withoutHeader("Authorization"));
    }

    @Test
    void storedDeltaLinksAreRequestedUnchanged() {
        wm.stubFor(get(anyUrl()).willReturn(okJson("{}")));
        var path = "/v1.0/drives/b!a_b/items/01ABC/delta()?token=aHR0cHM%3d%2B&$deltatoken=x.y-z";

        client().page(client().link(wm.baseUrl() + path), DriveItem.class);

        assertThat(wm.getAllServeEvents().getFirst().getRequest().getUrl(), is(path));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "403 | text/html | <html/> | service returned status code 403 without a Microsoft Graph error body",
        "502 | text/html | <html/> | service returned status code 502 without a Microsoft Graph error body",
        "500 | application/json | not json | service returned status code 500 without a Microsoft Graph error body",
        "404 | application/json | {} | service returned status code 404 without a Microsoft Graph error body",
        "409 | text/plain | '' | service returned status code409 but no response body was found"
    })
    void errorsWithoutAGraphBodyKeepTheStatus(int status, String contentType, String body, String message) {
        wm.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(status).withHeader("Content-Type", contentType).withBody(body)));
        var client = client();

        var e = assertThrows(GraphApiException.class, () -> client.send(client.request(HttpMethod.GET, "/me"), ChatMessage.class));

        assertThat(e.getResponseStatusCode(), is(status));
        assertThat(e.getMessage(), is(message));
        assertThat(e.getCode(), nullValue());
    }

    @Test
    void errorExposesTheGraphCodeMessageAndHeaders() {
        wm.stubFor(get(anyUrl()).willReturn(jsonResponse("{\"error\":{\"code\":\"itemNotFound\",\"message\":\"Gone\"}}", 410)
            .withHeader("request-id", "r1")));
        var client = client();

        var e = assertThrows(GraphApiException.class, () -> client.stream(client.request(HttpMethod.GET, "/me")));

        assertThat(e.getResponseStatusCode(), is(410));
        assertThat(e.getCode(), is("itemNotFound"));
        assertThat(e.getMessage(), is("Gone"));
        assertThat(e.getResponseHeaders().get("request-id").iterator().next(), is("r1"));
    }

    @Test
    void emptyResponsesHaveNoBodyToParse() {
        wm.stubFor(get(anyUrl()).willReturn(noContent()));
        wm.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(202)));
        wm.stubFor(patch(anyUrl()).willReturn(ok()));
        var client = client();

        assertThat(client.send(client.request(HttpMethod.GET, "/me"), ChatMessage.class), nullValue());
        assertThat(client.stream(client.request(HttpMethod.GET, "/me")), nullValue());
        assertThat(client.send(client.request(HttpMethod.PATCH, "/me"), ChatMessage.class), nullValue());
        client.execute(GraphClient.withBody(client.request(HttpMethod.POST, "/me/sendMail"), Map.of()));
    }
}
