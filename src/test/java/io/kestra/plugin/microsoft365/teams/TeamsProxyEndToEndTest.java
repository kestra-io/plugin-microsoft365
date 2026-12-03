package io.kestra.plugin.microsoft365.teams;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.AuthenticatingProxy;
import io.kestra.plugin.microsoft365.ProxyTestHelper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;

@KestraTest
class TeamsProxyEndToEndTest {
    @RegisterExtension
    static WireMockExtension webhook = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void webhookCallGoesThroughTheAuthenticatingProxy() throws Exception {
        webhook.stubFor(post(urlPathEqualTo("/webhook")).willReturn(ok()));

        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, ProxyTestHelper.PASSWORD)) {
            var task = TeamsIncomingWebhook.builder()
                .url(webhook.baseUrl() + "/webhook")
                .payload(Property.ofValue("{\"text\":\"hello\"}"))
                .proxy(ProxyTestHelper.proxyConfiguration(proxy))
                .build();

            task.run(runContextFactory.of());

            webhook.verify(postRequestedFor(urlPathEqualTo("/webhook")).withRequestBody(equalTo("{\"text\":\"hello\"}")));
            assertThat(proxy.authenticatedRequests(), hasItem(startsWith("POST " + webhook.baseUrl())));
        }
    }
}
