package io.kestra.plugin.microsoft365.dynamics365.businesscentral;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.AuthenticatingProxy;
import io.kestra.plugin.microsoft365.ProxyTestHelper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;

@KestraTest
class ProxyEndToEndTest {
    @RegisterExtension
    static WireMockExtension api = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void dynamicsCallsGoThroughTheAuthenticatingProxy() throws Exception {
        api.stubFor(get(urlPathEqualTo("/v2.0/tenant/production/api/v2.0/companies"))
            .willReturn(okJson("{\"value\":[{\"id\":\"company-1\",\"name\":\"Cronus\"}]}")));

        try (var proxy = new AuthenticatingProxy(ProxyTestHelper.USERNAME, ProxyTestHelper.PASSWORD)) {
            var task = TestableListCompanies.builder()
                .tenantId(Property.ofValue("tenant"))
                .clientId(Property.ofValue("client"))
                .clientSecret(Property.ofValue("secret"))
                .environment(Property.ofValue("production"))
                .apiEndpoint(Property.ofValue(api.baseUrl()))
                .proxy(ProxyTestHelper.proxyConfiguration(proxy))
                .build();

            var output = task.run(runContextFactory.of(Map.of()));

            assertThat(output.getSize(), is(1));
            assertThat(proxy.authenticatedRequests(), hasItem(startsWith("GET " + api.baseUrl())));
        }
    }
}
