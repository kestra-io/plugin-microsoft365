package io.kestra.plugin.microsoft365;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;

import java.net.Proxy;
import java.time.Duration;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;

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

    @FunctionalInterface
    public interface CredentialFactory {
        TokenCredential create(RunContext runContext, Optional<ProxySupport.RenderedProxy> proxy) throws Exception;
    }

    /**
     * Requests a token from a credential built for a proxy that refuses tunnels, and checks the token-call CONNECT
     * reached that proxy. Authentication itself is covered by ProxySupportTest.
     */
    public static void assertTokenCallsUseProxy(RunContext runContext, CredentialFactory factory) throws Exception {
        try (var proxy = new AuthenticatingProxy(USERNAME, PASSWORD, true)) {
            var credential = factory.create(runContext, ProxySupport.render(runContext, proxyConfiguration(proxy)));
            var subscription = credential.getToken(new TokenRequestContext().addScopes("https://graph.microsoft.com/.default"))
                .subscribe(token -> { }, error -> { });
            try {
                var deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
                while (proxy.attemptedRequests().isEmpty() && System.nanoTime() < deadline) {
                    Thread.sleep(50);
                }
            } finally {
                subscription.dispose();
            }

            assertThat(proxy.attemptedRequests(), hasItem("CONNECT login.microsoftonline.com:443"));
        }
    }
}
