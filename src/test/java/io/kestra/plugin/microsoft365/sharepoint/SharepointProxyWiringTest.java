package io.kestra.plugin.microsoft365.sharepoint;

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
class SharepointProxyWiringTest {
    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void sharepointTasksSendGraphCallsThroughTheProxy() throws Exception {
        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, ProxyTestHelper.PASSWORD)) {
            var task = Delete.builder()
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .siteId(Property.ofValue("site"))
                .proxy(proxyConfiguration(proxy))
                .build();

            var runContext = runContextFactory.of();
            assertGraphCallsGoThroughProxy(task.connection(runContext).createClient(runContext), proxy, graph);
        }
    }

    @Test
    void sharepointTokenCallsUseTheProxy() throws Exception {
        var client = new ProxyTestHelper.RecordingHttpClient();
        var task = Delete.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .clientSecret(Property.ofValue("secret"))
            .siteId(Property.ofValue("site"))
            .build();

        var runContext = runContextFactory.of();
        ProxyTestHelper.assertTokenCallsUse(client, task.connection(runContext).credential(runContext, ProxyTestHelper.proxyUsing(client)));
    }
}
