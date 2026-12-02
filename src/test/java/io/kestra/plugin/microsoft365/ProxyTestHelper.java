package io.kestra.plugin.microsoft365;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.StringWriter;
import java.math.BigInteger;
import java.net.Proxy;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Date;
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

    /** A throwaway self-signed certificate and its private key as one PEM string, generated in memory. */
    public static String generatePemCertificate() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();

        var subject = new X500Name("CN=proxy-test");
        var now = Instant.now();
        var certificate = new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(
            subject, BigInteger.ONE, Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(1))),
            subject, keyPair.getPublic()
        ).build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));

        var pem = new StringWriter();
        try (var writer = new JcaPEMWriter(pem)) {
            writer.writeObject(new JcaPKCS8Generator(keyPair.getPrivate(), null));
            writer.writeObject(certificate);
        }
        return pem.toString();
    }
}
