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
    title = "List Microsoft Defender XDR incidents",
    description = """
        Lists incidents from the Microsoft Graph security API (`/security/incidents`) in the order Microsoft Graph
        returns them, following `@odata.nextLink` until `top` incidents are collected. Requires the Microsoft Graph
        application permission SecurityIncident.Read.All.
        """
)
@Plugin(
    examples = {
        @Example(
            title = "List active high-severity incidents with their alerts",
            full = true,
            code = """
                id: defender_list_incidents
                namespace: company.security

                tasks:
                  - id: list_incidents
                    type: io.kestra.plugin.microsoft365.defender.ListIncidents
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    severity: HIGH
                    status: ACTIVE
                    expandAlerts: true
                    top: 20

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.list_incidents.incidents | jq('[.[].displayName]') | first }}"
                """
        )
    }
)
public class ListIncidents extends AbstractDefender implements RunnableTask<ListIncidents.Output> {
    // Microsoft Graph returns at most 50 incidents per page
    private static final int PAGE_SIZE = 50;

    @Schema(
        title = "OData filter",
        description = "Raw OData `$filter` expression, e.g. `assignedTo eq 'soc@company.com'`. Combined with `severity` and `status` using `and`."
    )
    @PluginProperty(group = "processing")
    private Property<String> filter;

    @Schema(
        title = "Severity",
        description = "Only return incidents with this severity. Allowed values: `INFORMATIONAL`, `LOW`, `MEDIUM`, `HIGH`."
    )
    @PluginProperty(group = "processing")
    private Property<Severity> severity;

    @Schema(
        title = "Status",
        description = "Only return incidents with this status. Allowed values: `ACTIVE`, `IN_PROGRESS`, `RESOLVED`, `REDIRECTED`, `AWAITING_ACTION`."
    )
    @PluginProperty(group = "processing")
    private Property<IncidentStatus> status;

    @Schema(
        title = "Include alerts",
        description = "Expand the alerts of each incident (`$expand=alerts`). Default `false`."
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Boolean> expandAlerts = Property.ofValue(false);

    @Schema(
        title = "Maximum number of incidents",
        description = "Between 1 and 2000. Default `100`."
    )
    @Builder.Default
    @PluginProperty(group = "processing")
    private Property<Integer> top = Property.ofValue(DEFAULT_TOP);

    @Schema(
        title = "How to output the incidents",
        description = """
            FETCH - outputs the incidents as `incidents`
            FETCH_ONE - outputs the first incident as `incident`
            STORE - stores the incidents in an ION file and outputs its `uri`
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
        var rStatus = runContext.render(status).as(IncidentStatus.class).orElse(null);
        var rFilter = renderFilter(runContext, filter, severity, DefenderUtils.eqClause("status", rStatus));
        var rExpandAlerts = runContext.render(expandAlerts).as(Boolean.class).orElse(false);
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);

        runContext.logger().info("Listing up to {} Defender incidents (filter: {})", rTop, rFilter);

        var client = graphClient(runContext);
        List<Map<String, Object>> incidents;
        try {
            var request = client.request(HttpMethod.GET, "/security/incidents{?%24expand,%24filter,%24top}");
            request.addQueryParameter("%24top", Math.min(rTop, PAGE_SIZE));
            if (rFilter != null) {
                request.addQueryParameter("%24filter", rFilter);
            }
            if (rExpandAlerts) {
                request.addQueryParameter("%24expand", "alerts");
            }
            incidents = DefenderUtils.collectPages(
                client.page(request, DefenderUtils.mapType()),
                Page::value,
                Page::nextLink,
                next -> client.page(client.link(next), DefenderUtils.mapType()),
                rTop
            );
        } catch (ApiException e) {
            throw DefenderUtils.graphError(e, "list incidents");
        }

        runContext.logger().info("Retrieved {} Defender incidents", incidents.size());

        var fetched = fetch(runContext, rFetchType, DefenderUtils.toMaps(incidents));
        return Output.builder()
            .incidents(fetched.items())
            .incident(fetched.first())
            .uri(fetched.uri())
            .count(incidents.size())
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Incidents (FETCH)", description = "Incident objects with the Microsoft Graph field names.")
        private final List<Map<String, Object>> incidents;

        @Schema(title = "First incident (FETCH_ONE)")
        private final Map<String, Object> incident;

        @Schema(title = "URI of the ION file with the incidents (STORE)")
        private final URI uri;

        @Schema(title = "Number of incidents retrieved")
        private final int count;
    }
}
