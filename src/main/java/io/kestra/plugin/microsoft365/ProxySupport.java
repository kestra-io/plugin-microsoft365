package io.kestra.plugin.microsoft365;

import com.azure.core.credential.TokenCredential;
import com.azure.core.http.HttpClient;
import com.azure.core.http.ProxyOptions;
import com.azure.core.http.netty.NettyAsyncHttpClientBuilder;
import com.azure.identity.CredentialBuilderBase;
import com.microsoft.graph.core.authentication.AzureIdentityAuthenticationProvider;
import com.microsoft.graph.core.requests.GraphClientFactory;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.runners.RunContext;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Optional;

/**
 * Single place where the {@code proxy} property is turned into the two HTTP stacks this plugin talks through besides
 * Kestra's own client: OkHttp for Microsoft Graph calls and azure-core (Netty) for token calls.
 */
public final class ProxySupport {
    public static final String PROXY_DESCRIPTION = """
        HTTP or SOCKS proxy used for Microsoft Graph, token and API calls. Set `type` to `HTTP` or `SOCKS`, \
        otherwise the proxy is ignored. `username` and `password` enable Basic proxy authentication (HTTP proxies only \
        for Microsoft Graph calls). When set, it takes precedence over the JVM proxy settings; when omitted, no proxy \
        is used.
        """;

    private static final String IMDS_HOST = "169.254.169.254";

    private ProxySupport() {
    }

    public record RenderedProxy(Proxy.Type type, String host, int port, String username, String password) {
        public boolean hasCredentials() {
            return StringUtils.isNotEmpty(username);
        }

        @Override
        public String toString() {
            return type + " " + host + ":" + port;
        }
    }

    public static Optional<RenderedProxy> render(RunContext runContext, ProxyConfiguration proxy) throws IllegalVariableEvaluationException {
        if (proxy == null) {
            return Optional.empty();
        }

        var type = runContext.render(proxy.getType()).as(Proxy.Type.class).orElse(Proxy.Type.DIRECT);
        var address = runContext.render(proxy.getAddress()).as(String.class).orElse(null);
        if (type == Proxy.Type.DIRECT || StringUtils.isBlank(address)) {
            return Optional.empty();
        }

        var port = runContext.render(proxy.getPort()).as(Integer.class)
            .orElseThrow(() -> new IllegalArgumentException("proxy.port is required when proxy.address is set"));
        var username = runContext.render(proxy.getUsername()).as(String.class).orElse(null);
        var password = runContext.render(proxy.getPassword()).as(String.class).orElse(null);
        if (StringUtils.isNotEmpty(username) && password == null) {
            throw new IllegalArgumentException("proxy.password is required when proxy.username is set");
        }

        return Optional.of(new RenderedProxy(type, address, port, username, password));
    }

    public static OkHttpClient okHttpClient(RenderedProxy proxy) {
        if (proxy.type() == Proxy.Type.SOCKS && proxy.hasCredentials()) {
            throw new IllegalArgumentException(
                "SOCKS proxy authentication is not supported for Microsoft Graph calls: remove proxy.username and proxy.password or use an HTTP proxy");
        }

        var builder = GraphClientFactory.create()
            .proxy(new Proxy(proxy.type(), InetSocketAddress.createUnresolved(proxy.host(), proxy.port())));

        if (proxy.hasCredentials()) {
            var basic = Credentials.basic(proxy.username(), proxy.password());
            // OkHttp only calls this on a 407; returning null once the header was sent avoids an authentication loop.
            builder.proxyAuthenticator((route, response) -> response.request().header("Proxy-Authorization") != null
                ? null
                : response.request().newBuilder().header("Proxy-Authorization", basic).build());
        }

        builder.addInterceptor(chain -> {
            var response = chain.proceed(chain.request());
            if (response.code() == 407) {
                response.close();
                throw new IOException("Proxy authentication failed for " + proxy.host() + ":" + proxy.port()
                    + ": check proxy.username and proxy.password");
            }
            return response;
        });

        return builder.build();
    }

    public static HttpClient azureHttpClient(RenderedProxy proxy) {
        var type = proxy.type() == Proxy.Type.SOCKS ? ProxyOptions.Type.SOCKS5 : ProxyOptions.Type.HTTP;
        var options = new ProxyOptions(type, new InetSocketAddress(proxy.host(), proxy.port()))
            // The managed identity endpoint is link-local and unreachable through a proxy.
            .setNonProxyHosts(IMDS_HOST);
        if (proxy.hasCredentials()) {
            options.setCredentials(proxy.username(), proxy.password());
        }

        return new NettyAsyncHttpClientBuilder().proxy(options).build();
    }

    /**
     * Routes the token calls of a credential through the proxy. Uses {@code httpClient(..)} on purpose: the deprecated
     * {@code proxyOptions(..)} drops the proxy credentials.
     */
    public static <T extends CredentialBuilderBase<T>> T withProxy(T builder, Optional<RenderedProxy> proxy) {
        proxy.ifPresent(p -> builder.httpClient(azureHttpClient(p)));
        return builder;
    }

    public static GraphServiceClient graphClient(TokenCredential credential, Optional<RenderedProxy> proxy, String... scopes) {
        if (proxy.isEmpty()) {
            return new GraphServiceClient(credential, scopes);
        }

        // Same provider GraphServiceClient(TokenCredential, String...) builds, so the bearer token stays restricted to the Graph hosts.
        var authenticationProvider = new AzureIdentityAuthenticationProvider(credential, new String[0], scopes);
        return new GraphServiceClient(authenticationProvider, okHttpClient(proxy.get()));
    }
}
