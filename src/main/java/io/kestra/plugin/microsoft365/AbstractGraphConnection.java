package io.kestra.plugin.microsoft365;

import com.azure.core.credential.TokenCredential;
import com.azure.identity.ClientCertificateCredentialBuilder;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractGraphConnection extends Task implements MicrosoftGraphConnectionInterface {
    protected Property<String> tenantId;
    protected Property<String> clientId;
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> clientSecret;
    @PluginProperty(secret = true, group = "advanced")
    @ToString.Exclude
    protected Property<String> pemCertificate;

    @Schema(title = "Proxy", description = ProxySupport.PROXY_DESCRIPTION)
    @PluginProperty(group = "connection")
    @ToString.Exclude
    protected ProxyConfiguration proxy;

    public GraphServiceClient graphClient(RunContext runContext) throws IllegalVariableEvaluationException {
        var rProxy = ProxySupport.render(runContext, this.proxy);
        return ProxySupport.graphClient(this.credentials(runContext, rProxy), rProxy);
    }

    protected TokenCredential credentials(RunContext runContext) throws IllegalVariableEvaluationException {
        return this.credentials(runContext, ProxySupport.render(runContext, this.proxy));
    }

    protected TokenCredential credentials(RunContext runContext, Optional<ProxySupport.RenderedProxy> rProxy) throws IllegalVariableEvaluationException {
        final String tenantId = runContext.render(this.tenantId).as(String.class).orElse(null);
        final String clientId = runContext.render(this.clientId).as(String.class).orElse(null);

        if (StringUtils.isBlank(tenantId) || StringUtils.isBlank(clientId)) {
            throw new IllegalArgumentException("tenantId and clientId are required for authentication");
        }

        // Option 1: Client Secret authentication (recommended for most scenarios)
        final String clientSecret = runContext.render(this.clientSecret).as(String.class).orElse(null);
        if(StringUtils.isNotBlank(clientSecret)) {
            runContext.logger().info("Authentication is using Client Secret Credentials");
            return ProxySupport.withProxy(new ClientSecretCredentialBuilder()
                .clientId(clientId)
                .tenantId(tenantId)
                .clientSecret(clientSecret), rProxy)
                .build();
        }

        // Option 2: Client Certificate authentication (alternative for enhanced security)
        final String pemCertificate = runContext.render(this.pemCertificate).as(String.class).orElse(null);
        if(StringUtils.isNotBlank(pemCertificate)) {
            runContext.logger().info("Authentication is using Client Certificate Credentials");
            return ProxySupport.withProxy(new ClientCertificateCredentialBuilder()
                .clientId(clientId)
                .tenantId(tenantId)
                .pemCertificate(new ByteArrayInputStream(pemCertificate.getBytes(StandardCharsets.UTF_8))), rProxy)
                .build();
        }

        // Fallback: Default Azure Credential (for managed identities)
        runContext.logger().info("Authentication is using Default Azure Credentials");
        return ProxySupport.withProxy(new DefaultAzureCredentialBuilder().tenantId(tenantId), rProxy).build();
    }
}
