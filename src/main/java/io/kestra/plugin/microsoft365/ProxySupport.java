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
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import reactor.netty.resources.ConnectionProvider;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProxySupport {
    public static final String PROXY_DESCRIPTION = """
        HTTP or SOCKS proxy used for Microsoft Graph, token and API calls. Set `type` to `HTTP` or `SOCKS`, \
        otherwise the proxy is ignored. `username` and `password` enable Basic proxy authentication (HTTP proxies only \
        for Microsoft Graph calls). When set, it takes precedence over the JVM proxy settings; when omitted, no proxy \
        is used.
        """;

    private static final String NON_PROXY_HOSTS = "169.254.169.254|localhost|127.0.0.1";

    private ProxySupport() {
    }

    public static class RenderedProxy {
        private final Proxy.Type type;
        private final String host;
        private final int port;
        private final String username;
        private final String password;

        public RenderedProxy(Proxy.Type type, String host, int port, String username, String password) {
            this.type = type;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
        }

        public Proxy.Type type() {
            return type;
        }

        public String host() {
            return host;
        }

        public int port() {
            return port;
        }

        public String username() {
            return username;
        }

        public String password() {
            return password;
        }

        public boolean hasCredentials() {
            return StringUtils.isNotEmpty(username);
        }

        public HttpClient azureHttpClient() {
            var azureType = type == Proxy.Type.SOCKS ? ProxyOptions.Type.SOCKS5 : ProxyOptions.Type.HTTP;
            var options = new ProxyOptions(azureType, new InetSocketAddress(host, port))
                // Managed identity endpoints (IMDS, or localhost on App Service, Arc and Service Fabric) must not reach the proxy.
                .setNonProxyHosts(NON_PROXY_HOSTS);
            if (hasCredentials()) {
                options.setCredentials(username, password);
            }

            // Unpooled on purpose: the global pool is keyed per built client, so each run would leave a pool entry and an open tunnel behind until the worker restarts.
            return new NettyAsyncHttpClientBuilder()
                .proxy(options)
                .connectionProvider(ConnectionProvider.newConnection())
                .build();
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

        // OkHttp throws a generic IOException when the CONNECT tunnel is refused, so remember that it was the proxy credentials.
        var proxyAuthenticationFailed = new AtomicBoolean();
        builder.proxyAuthenticator((route, response) -> {
            // OkHttp only calls this on a 407; giving up once the header was sent avoids an authentication loop.
            if (!proxy.hasCredentials() || response.request().header("Proxy-Authorization") != null) {
                proxyAuthenticationFailed.set(true);
                return null;
            }
            return response.request().newBuilder()
                .header("Proxy-Authorization", Credentials.basic(proxy.username(), proxy.password()))
                .build();
        });

        builder.addInterceptor(chain -> {
            final Response response;
            try {
                response = chain.proceed(chain.request());
            } catch (IOException e) {
                throw proxyAuthenticationFailed.get() ? proxyAuthenticationFailure(proxy, e) : e;
            }
            if (response.code() == 407) {
                response.close();
                throw proxyAuthenticationFailure(proxy, null);
            }
            return response;
        });

        return builder.build();
    }

    private static IOException proxyAuthenticationFailure(RenderedProxy proxy, IOException cause) {
        return new IOException("Proxy authentication failed for " + proxy.host() + ":" + proxy.port()
            + ": check proxy.username and proxy.password", cause);
    }

    /**
     * Routes the token calls of a credential through the proxy. Uses {@code httpClient(..)} on purpose: the deprecated
     * {@code proxyOptions(..)} drops the proxy credentials.
     */
    public static <T extends CredentialBuilderBase<T>> T withProxy(T builder, Optional<RenderedProxy> proxy) {
        proxy.ifPresent(p -> builder.httpClient(p.azureHttpClient()));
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
