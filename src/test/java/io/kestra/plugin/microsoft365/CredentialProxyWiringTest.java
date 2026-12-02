package io.kestra.plugin.microsoft365;

import com.azure.core.util.Configuration;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.microsoft365.defender.Trigger;
import io.kestra.plugin.microsoft365.oneshare.Delete;
import io.kestra.plugin.microsoft365.teams.adaptivecards.Send;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static io.kestra.plugin.microsoft365.ProxyTestHelper.assertTokenCallsUseProxy;

@KestraTest
class CredentialProxyWiringTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static String pem() throws IOException {
        return new String(ProxyTestHelper.class.getResourceAsStream("/proxy-test-certificate.pem").readAllBytes(), StandardCharsets.UTF_8);
    }

    private static Delete.DeleteBuilder<?, ?> task() {
        return Delete.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"));
    }

    @Test
    void clientSecretTokenCallsUseTheProxy() throws Exception {
        var task = task().clientSecret(Property.ofValue("secret")).build();

        assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credentials(rc, rProxy));
    }

    @Test
    void certificateTokenCallsUseTheProxy() throws Exception {
        var task = task().pemCertificate(Property.ofValue(pem())).build();

        assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credentials(rc, rProxy));
    }

    // The default chain only issues token calls once its environment credential is configured; the global azure configuration stands in for env vars.
    private static void withEnvironmentCredentials(ThrowingRunnable body) throws Exception {
        var configuration = Configuration.getGlobalConfiguration();
        configuration.put("AZURE_CLIENT_ID", "client").put("AZURE_TENANT_ID", "tenant").put("AZURE_CLIENT_SECRET", "secret");
        try {
            body.run();
        } finally {
            configuration.remove("AZURE_CLIENT_ID");
            configuration.remove("AZURE_TENANT_ID");
            configuration.remove("AZURE_CLIENT_SECRET");
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    void defaultAzureTokenCallsUseTheProxy() throws Exception {
        var task = task().build();

        withEnvironmentCredentials(() -> assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credentials(rc, rProxy)));
    }

    @Test
    void usernamePasswordTokenCallsUseTheProxy() throws Exception {
        var task = Send.builder()
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"))
            .username(Property.ofValue("user@example.com"))
            .password(Property.ofValue("user-password"))
            .build();

        assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> task.credentials(rc, rProxy));
    }

    private static Trigger.TriggerBuilder<?, ?> trigger() {
        return Trigger.builder()
            .id("defender")
            .tenantId(Property.ofValue("tenant"))
            .clientId(Property.ofValue("client"));
    }

    @Test
    void triggerClientSecretTokenCallsUseTheProxy() throws Exception {
        var trigger = (AbstractMicrosoft365Trigger) trigger().clientSecret(Property.ofValue("secret")).build();

        assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> trigger.credentials(rc, rProxy));
    }

    @Test
    void triggerCertificateTokenCallsUseTheProxy() throws Exception {
        var trigger = (AbstractMicrosoft365Trigger) trigger().pemCertificate(Property.ofValue(pem())).build();

        assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> trigger.credentials(rc, rProxy));
    }

    @Test
    void triggerDefaultAzureTokenCallsUseTheProxy() throws Exception {
        var trigger = (AbstractMicrosoft365Trigger) trigger().build();

        withEnvironmentCredentials(() -> assertTokenCallsUseProxy(runContextFactory.of(), (rc, rProxy) -> trigger.credentials(rc, rProxy)));
    }
}
