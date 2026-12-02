package io.kestra.plugin.microsoft365.dynamics365;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.ProxyTestHelper;
import io.kestra.plugin.microsoft365.dynamics365.businesscentral.TestableListCompanies;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

@KestraTest
class DynamicsCredentialProxyWiringTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void clientSecretTokenCallsUseTheProxy() throws Exception {
        var task = (AbstractDynamics365Task) TestableListCompanies.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .clientSecret(Property.ofValue("secret"))
            .build();

        ProxyTestHelper.assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credential(rc, rProxy));
    }

    @Test
    void certificateTokenCallsUseTheProxy() throws Exception {
        var pem = new String(ProxyTestHelper.class.getResourceAsStream("/proxy-test-certificate.pem").readAllBytes(), StandardCharsets.UTF_8);
        var task = (AbstractDynamics365Task) TestableListCompanies.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .pemCertificate(Property.ofValue(pem))
            .build();

        ProxyTestHelper.assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credential(rc, rProxy));
    }
}
