package io.kestra.plugin.microsoft365.sharepoint;

import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import com.microsoft.kiota.ApiException;

import io.kestra.plugin.microsoft365.GraphDownloadErrors;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.io.InputStream;
import java.net.URI;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Download SharePoint file to storage",
    description = "Downloads a file by ID or path from a document library and stores it in Kestra internal storage (`kestra:///`). Requires Microsoft Graph permissions Files.Read.All and Sites.Read.All."
)
@Plugin(
    examples = {
        @Example(
            title = "Download a file from SharePoint",
            full = true,
            code = """
                id: microsoft365_sharepoint_download
                namespace: company.team

                tasks:
                  - id: download
                    type: io.kestra.plugin.microsoft365.sharepoint.Download
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    siteId: "contoso.sharepoint.com,2C712604-1370-44E7-A1F5-426573FDA80A,2D2244C3-251A-49EA-93A8-39E1C3A060FE"
                    driveId: "b!BCTBCKSP50iysCOFPU"
                    itemId: "01BYE5RZ6QN3ZWBTURF3F43DSUNZYRZD5Q"
                """
        ),
        @Example(
            title = "Download a file by path",
            full = true,
            code = """
                id: microsoft365_sharepoint_download_by_path
                namespace: company.team

                tasks:
                  - id: download
                    type: io.kestra.plugin.microsoft365.sharepoint.Download
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    siteId: "contoso.sharepoint.com,2C712604-1370-44E7-A1F5-426573FDA80A,2D2244C3-251A-49EA-93A8-39E1C3A060FE"
                    driveId: "b!BCTBCKSP50iysCOFPU"
                    itemPath: "/Documents/report.pdf"
                """
        )
    }
)
public class Download extends AbstractSharepointTask implements RunnableTask<Download.Output> {

    @Schema(
        title = "Item ID",
        description = "ID of the file to download; either itemId or itemPath is required"
    )
    @PluginProperty(group = "advanced")
    private Property<String> itemId;

    @Schema(
        title = "Item path",
        description = "Path relative to the drive root (e.g., '/Documents/file.txt'); either itemPath or itemId is required"
    )
    @PluginProperty(group = "advanced")
    private Property<String> itemPath;

    @Override
    public Output run(RunContext runContext) throws Exception {
        SharepointConnection connection = this.connection(runContext);
        GraphClient client = connection.createClient(runContext);
        String driveId = connection.getDriveId(runContext, client);

        String itemRef;
        if (itemId != null) {
            itemRef = runContext.render(itemId).as(String.class).orElseThrow();
        } else if (itemPath != null) {
            itemRef = "root:%s:".formatted(runContext.render(itemPath).as(String.class).orElseThrow());
        } else {
            throw new IllegalArgumentException("Either itemId or itemPath must be provided");
        }


        DriveItem driveItem;
        InputStream content;
        try {
            // metadata still drives the outputs, the content call only returns bytes
            driveItem = client.send(client.request(HttpMethod.GET, "/drives/{}/items/{}", driveId, itemRef), DriveItem.class);
            content = client.stream(client.request(HttpMethod.GET, "/drives/{}/items/{}/content", driveId, itemRef));
        } catch (ApiException e) {
            // a wrong itemId or itemPath fails on the metadata call, so both belong in the same handler
            throw GraphDownloadErrors.of(e, itemRef, driveId);
        }

        // Graph answers some items with no body at all, which would otherwise surface as a bare NPE from putFile
        if (content == null) {
            throw new IllegalStateException(
                "Failed to download item '%s': no content stream received from Microsoft Graph".formatted(itemRef)
            );
        }

        URI fileUri;
        try (InputStream fileStream = content) {
            fileUri = runContext.storage().putFile(fileStream, driveItem.name());
        }

        return Output.builder()
            .itemId(driveItem.id())
            .name(driveItem.name())
            .uri(fileUri.toString())
            .size(driveItem.size())
            .webUrl(driveItem.webUrl())
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "ID of the downloaded item"
        )
        private String itemId;

        @Schema(
            title = "Name of the downloaded file"
        )
        private String name;

        @Schema(
            title = "URI of the file in Kestra internal storage"
        )
        private String uri;

        @Schema(
            title = "Size of the downloaded file in bytes"
        )
        private Long size;

        @Schema(
            title = "Web URL of the file in SharePoint"
        )
        private String webUrl;
    }
}
