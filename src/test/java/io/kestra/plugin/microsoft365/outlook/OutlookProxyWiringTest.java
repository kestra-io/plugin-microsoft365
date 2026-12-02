package io.kestra.plugin.microsoft365.outlook;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.AuthenticatingProxy;
import io.kestra.plugin.microsoft365.ProxyTestHelper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static io.kestra.plugin.microsoft365.ProxyTestHelper.assertGraphCallsGoThroughProxy;
import static io.kestra.plugin.microsoft365.ProxyTestHelper.proxyConfiguration;

@KestraTest
class OutlookProxyWiringTest {
    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void outlookTasksSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, ProxyTestHelper.PASSWORD)) {
            var task = Send.builder()
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertGraphCallsGoThroughProxy(task.createGraphClient(runContextFactory.of()), proxy, graph);
        }
    }

    @Test
    void outlookTriggersSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, ProxyTestHelper.PASSWORD)) {
            var trigger = MailReceivedTrigger.builder()
                .id("mail")
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .proxy(proxyConfiguration(proxy))
                .build();

            assertGraphCallsGoThroughProxy(trigger.createGraphClient(runContextFactory.of()), proxy, graph);
        }
    }

    @Test
    void outlookTaskTokenCallsUseTheProxy() throws Exception {
        var client = new ProxyTestHelper.RecordingHttpClient();
        var task = Send.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .clientSecret(Property.ofValue("secret"))
            .build();

        ProxyTestHelper.assertTokenCallsUse(client, task.credential(runContextFactory.of(), ProxyTestHelper.proxyUsing(client)));
    }

    @Test
    void outlookTriggerTokenCallsUseTheProxy() throws Exception {
        var client = new ProxyTestHelper.RecordingHttpClient();
        var trigger = MailReceivedTrigger.builder()
            .id("mail")
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .clientSecret(Property.ofValue("secret"))
            .build();

        ProxyTestHelper.assertTokenCallsUse(client, trigger.credential(runContextFactory.of(), ProxyTestHelper.proxyUsing(client)));
    }
}
