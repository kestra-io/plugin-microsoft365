package io.kestra.plugin.microsoft365.sharepoint;

import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import java.util.LinkedHashMap;
import java.util.Map;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.slf4j.Logger;

import java.util.Objects;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Plugin(
    examples = {
        @Example(
            title = "Move an item to another folder in SharePoint",
            full = true,
            code = """
                id: microsoft365_sharepoint_move
                namespace: company.team

                tasks:
                  - id: move
                    type: io.kestra.plugin.microsoft365.sharepoint.Move
                    tenantId: "{{ secret('AZURE_TENANT_ID') }}"
                    clientId: "{{ secret('AZURE_CLIENT_ID') }}"
                    clientSecret: "{{ secret('AZURE_CLIENT_SECRET') }}"
                    siteId: "contoso.sharepoint.com,2C712604-1370-44E7-A1F5-426573FDA80A,2D2244C3-251A-49EA-93A8-39E1C3A060FE"
                    driveId: "b!BCTBCKSP50iysCOFPU"
                    itemId: "01BYE5RZ6QN3ZWBTURF3F43DSUNZYRZD5Q"
                    destinationParentId: "01BYE5RZ6QN3ZWBTURF3F43DSUNZYRZD5Z"
                    newName: "renamed-document.txt"
                """
        )
    }
)
@Schema(
    title = "Move SharePoint file or folder",
    description = "Moves a DriveItem to another parent folder within the same drive and can rename it in the same call. Requires Microsoft Graph permissions Files.ReadWrite.All and Sites.ReadWrite.All."
)
public class Move extends AbstractSharepointTask implements RunnableTask<Move.Output> {

    @Schema(
        title = "Item ID",
        description = "Unique identifier of the file or folder to move"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> itemId;

    @Schema(
        title = "Destination parent folder ID",
        description = "ID of the destination folder (parent) to move the item into"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> destinationParentId;

    @Schema(
        title = "New name",
        description = "Optional new name for the moved item"
    )
    @PluginProperty(group = "advanced")
    private Property<String> newName;

    @Override
    public Output run(RunContext runContext) throws Exception {
        Logger logger = runContext.logger();

        SharepointConnection connection = this.connection(runContext);
        GraphClient client = connection.createClient(runContext);
        String driveId = connection.getDriveId(runContext, client);

        String rItemId = runContext.render(itemId).as(String.class).orElseThrow();
        String rDestinationParentId = runContext.render(destinationParentId).as(String.class).orElseThrow();
        String rNewName = runContext.render(newName).as(String.class).orElse(null);

        // Move: PATCH driveItem with new parentReference
        var update = new LinkedHashMap<String, Object>();
        update.put("@odata.type", "#microsoft.graph.driveItem");
        update.put("parentReference", Map.of("id", rDestinationParentId));

        // Optional rename
        if (rNewName != null && !rNewName.isBlank()) {
            update.put("name", rNewName);
        }

        var request = client.request(HttpMethod.PATCH, "/drives/{}/items/{}", driveId, rItemId);
        var moved = client.send(GraphClient.withBody(request, update), DriveItem.class);

        logger.info(
            "Successfully moved item '{}' to parent '{}'{}",
            rItemId,
            rDestinationParentId,
            (rNewName != null && !rNewName.isBlank()) ? " and renamed to '" + rNewName + "'" : ""
        );

        return Output.builder()
            .itemId(Objects.requireNonNull(moved).id())
            .itemName(moved.name())
            .parentId(moved.parentReference() != null ? moved.parentReference().id() : rDestinationParentId)
            .webUrl(moved.webUrl())
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "ID of the moved item",
            description = "Unique identifier of the moved file or folder"
        )
        private final String itemId;

        @Schema(
            title = "Name of the moved item",
            description = "Current name of the moved item (after optional rename)"
        )
        private final String itemName;

        @Schema(
            title = "Destination parent ID",
            description = "Parent folder ID where the item was moved"
        )
        private final String parentId;

        @Schema(
            title = "Web URL of the moved item"
        )
        private final String webUrl;
    }
}
