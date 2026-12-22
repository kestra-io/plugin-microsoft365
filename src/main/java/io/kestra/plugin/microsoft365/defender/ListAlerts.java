package io.kestra.plugin.microsoft365.defender;

import com.microsoft.kiota.ApiException;
import com.microsoft.kiota.HttpMethod;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.microsoft365.graph.Page;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URI;
import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List Microsoft Defender XDR alerts",
    description = """
        Lists alerts from the Microsoft Graph security API (`/security/alerts_v2`) in the order Microsoft Graph
        returns them, following `@odata.nextLink` until `top` alerts are collected. Requires the Microsoft Graph
        application permission SecurityAlert.Read.All.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "Store all new high-severity alerts in internal storage",
            full = true,
            code = """
                id: defender_list_high_alerts
                namespace: company.security

                inputs:
                  - id: severity
                    type: SELECT
                    values: [INFORMATIONAL, LOW, MEDIUM, HIGH]
                    defaults: HIGH

                tasks:
                  - id: list_alerts
                    type: io.kestra.plugin.microsoft365.defender.ListAlerts
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    severity: "{{ inputs.severity }}"
                    status: NEW
                    top: 200
                    fetchType: STORE

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.list_alerts.count }} open {{ inputs.severity }} alerts written to {{ outputs.list_alerts.uri }}"
                """
        ),
        @Example(
            title = "List Defender for Endpoint alerts with a raw OData filter",
            full = true,
            code = """
                id: defender_list_endpoint_alerts
                namespace: company.security

                tasks:
                  - id: list_alerts
                    type: io.kestra.plugin.microsoft365.defender.ListAlerts
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    filter: "serviceSource eq 'microsoftDefenderForEndpoint'"
                    top: 50
                    fetchType: FETCH
                """
        )
    }
)
public class ListAlerts extends AbstractDefender implements RunnableTask<ListAlerts.Output> {

    @Schema(
        title = "OData filter",
        description = "Raw OData `$filter` expression, e.g. `serviceSource eq 'microsoftDefenderForEndpoint'`. Combined with `severity` and `status` using `and`."
    )
    @PluginProperty(group = "processing")
    private Property<String> filter;

    @Schema(
        title = "Severity",
        description = "Only return alerts with this severity. Allowed values: `INFORMATIONAL`, `LOW`, `MEDIUM`, `HIGH`."
    )
    @PluginProperty(group = "processing")
    private Property<Severity> severity;

    @Schema(
        title = "Status",
        description = "Only return alerts with this status. Allowed values: `NEW`, `IN_PROGRESS`, `RESOLVED`."
    )
    @PluginProperty(group = "processing")
    private Property<AlertStatus> status;

    @Schema(
        title = "Maximum number of alerts",
        description = "Between 1 and 2000. Default `100`."
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> top = Property.ofValue(DEFAULT_TOP);

    @Schema(
        title = "How to output the alerts",
        description = """
            FETCH - outputs the alerts as `alerts`
            FETCH_ONE - outputs the first alert as `alert`
            STORE - stores the alerts in an ION file and outputs its `uri`
            NONE - only outputs `count`

            Default `FETCH`.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rTop = renderTop(runContext, top);
        var rStatus = runContext.render(status).as(AlertStatus.class).orElse(null);
        var rFilter = renderFilter(runContext, filter, severity, DefenderUtils.eqClause("status", rStatus));
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);

        runContext.logger().info("Listing up to {} Defender alerts (filter: {})", rTop, rFilter);

        var client = graphClient(runContext);
        List<Map<String, Object>> alerts;
        try {
            var request = client.request(HttpMethod.GET, "/security/alerts_v2{?%24filter,%24top}");
            request.addQueryParameter("%24top", rTop);
            if (rFilter != null) {
                request.addQueryParameter("%24filter", rFilter);
            }
            alerts = DefenderUtils.collectPages(
                client.page(request, DefenderUtils.mapType()),
                Page::value,
                Page::nextLink,
                next -> client.page(client.link(next), DefenderUtils.mapType()),
                rTop
            );
        } catch (ApiException e) {
            throw DefenderUtils.graphError(e, "list alerts");
        }

        runContext.logger().info("Retrieved {} Defender alerts", alerts.size());

        var fetched = fetch(runContext, rFetchType, DefenderUtils.toMaps(alerts));
        return Output.builder()
            .alerts(fetched.items())
            .alert(fetched.first())
            .uri(fetched.uri())
            .count(alerts.size())
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Alerts (FETCH)", description = "Alert objects with the Microsoft Graph field names.")
        private final List<Map<String, Object>> alerts;

        @Schema(title = "First alert (FETCH_ONE)")
        private final Map<String, Object> alert;

        @Schema(title = "URI of the ION file with the alerts (STORE)")
        private final URI uri;

        @Schema(title = "Number of alerts retrieved")
        private final int count;
    }
}
