package io.kestra.plugin.microsoft365.outlook;

import com.azure.identity.ClientSecretCredential;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.Duration;
import java.util.Optional;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.plugin.microsoft365.ProxySupport;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractMicrosoftGraphIdentityPollingTrigger extends AbstractTrigger implements PollingTriggerInterface {
    @Schema(title = "Azure tenant ID", description = "Entra tenant (directory) ID used for Graph auth")
    @NotNull
    @PluginProperty(group = "main")
    protected Property<String> tenantId;

    @Schema(title = "Azure client ID", description = "Application (client) ID of the Graph app registration")
    @NotNull
    @PluginProperty(group = "main")
    protected Property<String> clientId;

    @Schema(title = "Azure client secret", description = "Client secret for the app registration; required for client-credentials flow")
    @NotNull
    @PluginProperty(group = "main", secret = true)
    protected Property<String> clientSecret;

    @Schema(title = "User principal name", description = "Mailbox UPN/email to act on; defaults to app context when omitted")
    @PluginProperty(group = "advanced")
    protected Property<String> userPrincipalName;

    @Schema(title = "Scopes", description = "Space-separated Graph scopes; default uses `.default` application permissions")
    @Builder.Default
    @PluginProperty(group = "advanced")
    protected Property<String> scopes = Property.ofValue("https://graph.microsoft.com/.default");

    @Schema(title = "Polling interval", description = "ISO-8601 duration between polls; default PT5M")
    @Builder.Default
    @PluginProperty(group = "execution")
    protected Duration interval = Duration.ofMinutes(5);

    @Schema(title = "Proxy", description = ProxySupport.PROXY_DESCRIPTION)
    @PluginProperty(group = "connection")
    @ToString.Exclude
    protected ProxyConfiguration proxy;

    protected GraphServiceClient createGraphClient(RunContext runContext) throws Exception {
        var rProxy = ProxySupport.render(runContext, proxy);
        return ProxySupport.graphClient(credential(runContext, rProxy), rProxy);
    }

    protected ClientSecretCredential credential(RunContext runContext, Optional<ProxySupport.RenderedProxy> rProxy) throws Exception {
        var rTenantId = runContext.render(tenantId).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("tenantId is required for authentication"));
        var rClientId = runContext.render(clientId).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("clientId is required for authentication"));
        var rClientSecret = runContext.render(clientSecret).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("clientSecret is required for authentication"));

        return ProxySupport.withProxy(new ClientSecretCredentialBuilder()
            .tenantId(rTenantId)
            .clientId(rClientId)
            .clientSecret(rClientSecret), rProxy)
            .build();
    }

    protected Optional<String> getUserPrincipalName(RunContext runContext) throws Exception {
        if (userPrincipalName == null) return Optional.empty();
        return runContext.render(userPrincipalName).as(String.class);
    }

    @Override
    public Duration getInterval() {
        return this.interval;
    }
}
