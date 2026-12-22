package io.kestra.plugin.microsoft365;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.core.models.UploadSession;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.defender.Trigger;
import io.kestra.plugin.microsoft365.oneshare.Delete;
import io.kestra.plugin.microsoft365.teams.adaptivecards.Send;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static io.kestra.plugin.microsoft365.ProxyTestHelper.PASSWORD;
import static io.kestra.plugin.microsoft365.ProxyTestHelper.assertGraphCallsGoThroughProxy;
import static io.kestra.plugin.microsoft365.ProxyTestHelper.proxyConfiguration;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

@KestraTest
class ProxyGraphWiringTest {
    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void graphConnectionTasksSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, PASSWORD)) {
            var task = Delete.builder()
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertGraphCallsGoThroughProxy(task.graphClient(runContextFactory.of()), proxy, graph);
        }
    }

    @Test
    void delegatedConnectionTasksSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, PASSWORD)) {
            var task = Send.builder()
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .username(Property.ofValue("user@example.com"))
                .password(Property.ofValue("user-password"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertGraphCallsGoThroughProxy(task.graphClient(runContextFactory.of()), proxy, graph);
        }
    }

    @Test
    void graphTriggersSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, PASSWORD)) {
            var trigger = Trigger.builder()
                .id("defender")
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertGraphCallsGoThroughProxy(trigger.graphClient(runContextFactory.of()), proxy, graph);
        }
    }

    @Test
    void resumableUploadChunksGoThroughTheProxy() throws Exception {
        graph.stubFor(put(urlPathEqualTo("/upload")).willReturn(aResponse()
            .withStatus(201)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"id\":\"item-1\",\"name\":\"file.txt\"}")));

        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, PASSWORD)) {
            var session = new UploadSession();
            session.setUploadUrl("http://127.0.0.1:" + graph.getPort() + "/upload");
            session.setExpirationDateTime(OffsetDateTime.now().plusHours(1));
            session.setNextExpectedRanges(List.of("0-"));
            var content = "hello".getBytes(StandardCharsets.UTF_8);

            var item = new GraphResumableUpload().upload(
                runContextFactory.of(), proxyConfiguration(proxy), session,
                new ByteArrayInputStream(content), content.length, 320L * 1024,
                task -> task.upload()
            );

            assertThat(item.id(), is("item-1"));
            assertThat(proxy.authenticatedRequests(), hasItem("PUT " + session.getUploadUrl()));
        }
    }

    @Test
    void proxyCredentialsAreNotPartOfToString() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, PASSWORD)) {
            var task = Delete.builder()
                .tenantId(Property.ofValue("tenant"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertThat(task.toString(), not(containsString(PASSWORD)));
        }
    }
}
