package io.kestra.plugin.microsoft365;

import com.azure.core.http.HttpMethod;
import com.azure.core.http.HttpRequest;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import okhttp3.Request;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class ProxySupportTest {
    @RegisterExtension
    static WireMockExtension target = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort().dynamicHttpsPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    private static ProxyConfiguration configuration(int port, String username, String password) {
        return ProxyConfiguration.builder()
            .type(Property.ofValue(Proxy.Type.HTTP))
            .address(Property.ofValue("127.0.0.1"))
            .port(Property.ofValue(port))
            .username(Property.ofValue(username))
            .password(Property.ofValue(password))
            .build();
    }

    private ProxySupport.RenderedProxy rendered(int port, String password) throws Exception {
        return ProxySupport.render(runContextFactory.of(), configuration(port, "alice", password)).orElseThrow();
    }

    private String targetUrl() {
        return "http://127.0.0.1:" + target.getPort() + "/hello";
    }

    // 127.0.0.1 and localhost bypass the proxy for azure-core; the test proxy connects any other hostname to loopback.
    private String tunnelTargetUrl() {
        return "http://wiremock.test:" + target.getPort() + "/hello";
    }

    @Test
    void okHttpClientAnswersTheProxyChallengeThenSucceeds() throws Exception {
        target.stubFor(get(urlPathEqualTo("/hello")).willReturn(ok("hi")));

        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.okHttpClient(rendered(proxy.port(), "s3cret"));

            try (var response = client.newCall(new Request.Builder().url(targetUrl()).build()).execute()) {
                assertThat(response.code(), is(200));
                assertThat(response.body().string(), is("hi"));
            }

            assertThat(proxy.rejectedCount(), is(1));
            assertThat(proxy.authenticatedRequests(), hasItem("GET " + targetUrl()));
        }
    }

    @Test
    void okHttpClientFailsClearlyOnWrongProxyPassword() throws Exception {
        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.okHttpClient(rendered(proxy.port(), "wrong"));

            var exception = assertThrows(IOException.class,
                () -> client.newCall(new Request.Builder().url(targetUrl()).build()).execute());

            assertThat(exception.getMessage(), containsString("Proxy authentication failed for 127.0.0.1:" + proxy.port()));
            assertThat(exception.getMessage(), not(containsString("wrong")));
            assertThat(proxy.authenticatedRequests().size(), is(0));
        }
    }

    @Test
    void okHttpClientExplainsProxyAuthenticationFailureOnHttpsTargets() throws Exception {
        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.okHttpClient(rendered(proxy.port(), "wrong"));

            var exception = assertThrows(IOException.class, () -> client.newCall(
                new Request.Builder().url("https://127.0.0.1:" + target.getHttpsPort() + "/hello").build()).execute());

            assertThat(exception.getMessage(), containsString("Proxy authentication failed for 127.0.0.1:" + proxy.port()));
            assertThat(exception.getMessage(), not(containsString("wrong")));
            assertThat(proxy.authenticatedRequests().size(), is(0));
        }
    }

    @Test
    void networkFailuresThroughACredentiallessProxyAreNotReportedAsProxyAuthenticationFailures() throws Exception {
        try (var brokenProxy = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            var accepting = Thread.ofVirtual().start(() -> {
                try (var socket = brokenProxy.accept()) {
                    socket.getInputStream().read(new byte[1024]);
                    socket.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                } catch (IOException ignored) {
                    // the client gave up
                }
            });
            var proxy = new ProxySupport.RenderedProxy(Proxy.Type.HTTP, "127.0.0.1", brokenProxy.getLocalPort(), null, null);
            var client = ProxySupport.okHttpClient(proxy);

            var exception = assertThrows(IOException.class, () -> client.newCall(
                new Request.Builder().url("https://127.0.0.1:" + target.getHttpsPort() + "/hello").build()).execute());

            assertThat(exception.getMessage(), not(containsString("Proxy authentication failed")));
            accepting.join();
        }
    }

    @Test
    void azureHttpClientTunnelsThroughTheProxyWithCredentials() throws Exception {
        target.stubFor(get(urlPathEqualTo("/hello")).willReturn(ok("hi")));

        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.azureHttpClient(rendered(proxy.port(), "s3cret"));

            var response = client.send(new HttpRequest(HttpMethod.GET, tunnelTargetUrl())).block();

            assertThat(response.getStatusCode(), is(200));
            assertThat(response.getBodyAsString().block(), is("hi"));
            assertThat(proxy.authenticatedRequests(), hasItem("CONNECT wiremock.test:" + target.getPort()));
        }
    }

    @Test
    void azureHttpClientDoesNotFallBackToDirectOnWrongProxyPassword() throws Exception {
        target.stubFor(get(urlPathEqualTo("/hello")).willReturn(ok("hi")));

        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.azureHttpClient(rendered(proxy.port(), "wrong"));

            assertThrows(RuntimeException.class,
                () -> client.send(new HttpRequest(HttpMethod.GET, tunnelTargetUrl())).block());
            assertThat(proxy.authenticatedRequests().size(), is(0));
        }
    }

    @Test
    void azureHttpClientKeepsLocalManagedIdentityEndpointsOffTheProxy() throws Exception {
        target.stubFor(get(urlPathEqualTo("/hello")).willReturn(ok("hi")));

        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.azureHttpClient(rendered(proxy.port(), "s3cret"));

            var response = client.send(new HttpRequest(HttpMethod.GET, targetUrl())).block();

            assertThat(response.getStatusCode(), is(200));
            assertThat(proxy.authenticatedRequests().size(), is(0));
            assertThat(proxy.rejectedCount(), is(0));
        }
    }

    @Test
    void azureHttpClientReleasesItsTunnelAfterTheCall() throws Exception {
        target.stubFor(get(urlPathEqualTo("/hello")).willReturn(ok("hi")));

        try (var proxy = new AuthenticatingProxy("alice", "s3cret")) {
            var client = ProxySupport.azureHttpClient(rendered(proxy.port(), "s3cret"));

            client.send(new HttpRequest(HttpMethod.GET, tunnelTargetUrl())).flatMap(response -> response.getBodyAsString()).block();

            var deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (proxy.openTunnelCount() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertThat(proxy.openTunnelCount(), is(0));
        }
    }

    @Test
    void noProxyMeansNoRenderedProxy() throws Exception {
        var runContext = runContextFactory.of();

        assertThat(ProxySupport.render(runContext, null), is(Optional.empty()));
        assertThat(ProxySupport.render(runContext, ProxyConfiguration.builder().build()), is(Optional.empty()));
    }

    @Test
    void renderRejectsDirectOrOmittedTypeWhenAddressIsSet() {
        var runContext = runContextFactory.of();

        var direct = assertThrows(IllegalArgumentException.class, () -> ProxySupport.render(runContext,
            ProxyConfiguration.builder()
                .type(Property.ofValue(Proxy.Type.DIRECT))
                .address(Property.ofValue("proxy.example.com"))
                .port(Property.ofValue(3128))
                .build()));
        assertThat(direct.getMessage(), is("proxy.type must be HTTP or SOCKS when proxy.address is set"));

        var omitted = assertThrows(IllegalArgumentException.class, () -> ProxySupport.render(runContext,
            ProxyConfiguration.builder()
                .address(Property.ofValue("proxy.example.com"))
                .port(Property.ofValue(3128))
                .build()));
        assertThat(omitted.getMessage(), is("proxy.type must be HTTP or SOCKS when proxy.address is set"));
    }

    @Test
    void renderRejectsIncompleteConfiguration() {
        var runContext = runContextFactory.of();

        var missingPort = assertThrows(IllegalArgumentException.class, () -> ProxySupport.render(runContext,
            ProxyConfiguration.builder()
                .type(Property.ofValue(Proxy.Type.HTTP))
                .address(Property.ofValue("proxy.example.com"))
                .build()));
        assertThat(missingPort.getMessage(), containsString("proxy.port"));

        var missingPassword = assertThrows(IllegalArgumentException.class, () -> ProxySupport.render(runContext,
            ProxyConfiguration.builder()
                .type(Property.ofValue(Proxy.Type.HTTP))
                .address(Property.ofValue("proxy.example.com"))
                .port(Property.ofValue(3128))
                .username(Property.ofValue("alice"))
                .build()));
        assertThat(missingPassword.getMessage(), containsString("proxy.password"));
    }

    @Test
    void socksCredentialsAreRejectedForGraphCalls() throws Exception {
        var socks = ProxySupport.render(runContextFactory.of(), ProxyConfiguration.builder()
            .type(Property.ofValue(Proxy.Type.SOCKS))
            .address(Property.ofValue("proxy.example.com"))
            .port(Property.ofValue(1080))
            .username(Property.ofValue("alice"))
            .password(Property.ofValue("s3cret"))
            .build()).orElseThrow();

        var exception = assertThrows(IllegalArgumentException.class, () -> ProxySupport.okHttpClient(socks));
        assertThat(exception.getMessage(), containsString("SOCKS"));
    }

    @Test
    void renderedProxyNeverPrintsItsCredentials() throws Exception {
        var rendered = rendered(3128, "s3cret");

        assertThat(rendered.toString(), not(containsString("s3cret")));
        assertThat(rendered.toString(), not(containsString("alice")));
    }
}
