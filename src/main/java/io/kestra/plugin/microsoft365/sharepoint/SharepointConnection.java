package io.kestra.plugin.microsoft365.sharepoint;


import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import com.azure.identity.ClientSecretCredential;
import com.azure.identity.ClientSecretCredentialBuilder;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;

import java.util.Objects;
import java.util.Optional;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.plugin.microsoft365.ProxySupport;

@Getter
@Builder
public class SharepointConnection {

    @Schema(
        title = "Azure tenant ID",
        description = "Azure AD (Entra ID) tenant GUID used for Graph authentication"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> tenantId;

    @Schema(
        title = "Azure client ID",
        description = "Application (client) ID of the registered Entra ID app"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> clientId;

    @Schema(
        title = "Azure client secret",
        description = "Client secret for the app registration; required for client-credentials flow"
    )
    @NotNull
    @PluginProperty(group = "main", secret = true)
    private Property<String> clientSecret;

    @Schema(
        title = "SharePoint site ID",
        description = "Site identifier in Graph format `hostname,siteId,webId`"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> siteId;

    @Schema(
        title = "Drive ID",
        description = "Document library ID; if omitted the first drive returned for the site is used"
    )
    @PluginProperty(group = "advanced")
    private Property<String> driveId;

    @Schema(title = "Proxy", description = ProxySupport.PROXY_DESCRIPTION)
    @PluginProperty(group = "connection")
    private ProxyConfiguration proxy;

    public GraphClient createClient(RunContext runContext) throws Exception {
        var rProxy = ProxySupport.render(runContext, proxy);
        var scopes = new String[] { "https://graph.microsoft.com/.default" };

        return ProxySupport.graphClient(credential(runContext, rProxy), rProxy, scopes);
    }

    ClientSecretCredential credential(RunContext runContext, Optional<ProxySupport.RenderedProxy> rProxy) throws Exception {
        var rTenantId = runContext.render(tenantId).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("tenantId is required for authentication"));
        var rClientId = runContext.render(clientId).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("clientId is required for authentication"));
        var rClientSecret = runContext.render(clientSecret).as(String.class).orElseThrow(
            () -> new IllegalArgumentException("clientSecret is required for authentication"));

        return ProxySupport.withProxy(new ClientSecretCredentialBuilder()
            .clientId(rClientId)
            .clientSecret(rClientSecret)
            .tenantId(rTenantId), rProxy)
            .build();
    }

    public String getDriveId(RunContext runContext, GraphClient client) throws Exception {
        if (driveId != null){
            return runContext.render(driveId).as(String.class).orElseThrow();
        }

        var drives = client.page(client.request(HttpMethod.GET, "/sites/{}/drives", getSiteId(runContext)), DriveItem.Drive.class);
        return Objects.requireNonNull(drives.value()).getFirst().id();
    }

    public String getSiteId(RunContext runContext) throws Exception {
        return runContext.render(siteId).as(String.class).orElseThrow();
    }
}
