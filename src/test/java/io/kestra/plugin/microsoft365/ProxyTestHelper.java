package io.kestra.plugin.microsoft365;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.property.Property;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.core.http.HttpClient;
import com.azure.core.http.HttpRequest;
import com.azure.core.http.HttpResponse;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

public final class ProxyTestHelper {
    public static final String USERNAME = "alice";
    public static final String PASSWORD = "s3cret-proxy-password";

    private ProxyTestHelper() {
    }

    public static ProxyConfiguration proxyConfiguration(AuthenticatingProxy proxy) {
        return ProxyConfiguration.builder()
            .type(Property.ofValue(Proxy.Type.HTTP))
            .address(Property.ofValue("127.0.0.1"))
            .port(Property.ofValue(proxy.port()))
            .username(Property.ofValue(USERNAME))
            .password(Property.ofValue(PASSWORD))
            .build();
    }

    /**
     * Points the Graph client at a plain-http WireMock (the bearer token is only attached for the real Graph hosts, so
     * no token call is needed) and checks the call reached it through the authenticating proxy.
     */
    public static void assertGraphCallsGoThroughProxy(GraphServiceClient client, AuthenticatingProxy proxy, WireMockExtension graph) {
        graph.stubFor(get(urlPathEqualTo("/v1.0/me")).willReturn(aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"user-1\"}")));
        client.getRequestAdapter().setBaseUrl(graph.baseUrl().replace("localhost", "127.0.0.1") + "/v1.0");

        var user = client.me().get();

        assertThat(user.getId(), is("user-1"));
        assertThat(proxy.rejectedCount(), is(1));
        assertThat(proxy.authenticatedRequests(), hasItem("GET http://127.0.0.1:" + graph.getPort() + "/v1.0/me"));
    }

    public static final class RecordingHttpClient implements HttpClient {
        private final List<String> urls = new CopyOnWriteArrayList<>();

        @Override
        public Mono<HttpResponse> send(HttpRequest request) {
            urls.add(request.getUrl().toString());
            return Mono.error(new IOException("blocked by test"));
        }

        public List<String> urls() {
            return urls;
        }
    }

    public static Optional<ProxySupport.RenderedProxy> proxyUsing(RecordingHttpClient client) {
        return Optional.of(new ProxySupport.RenderedProxy(Proxy.Type.HTTP, "proxy.invalid", 3128, null, null) {
            @Override
            public HttpClient azureHttpClient() {
                return client;
            }
        });
    }

    /** Requests a token and checks the credential's first token call went through the proxied azure-core client. */
    public static void assertTokenCallsUse(RecordingHttpClient client, TokenCredential credential) throws InterruptedException {
        var subscription = credential.getToken(new TokenRequestContext().addScopes("https://graph.microsoft.com/.default"))
            .subscribe(token -> { }, error -> { });
        try {
            var deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (client.urls().isEmpty() && !subscription.isDisposed() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
        } finally {
            subscription.dispose();
        }
        assertThat(client.urls(), not(empty()));
    }
}
