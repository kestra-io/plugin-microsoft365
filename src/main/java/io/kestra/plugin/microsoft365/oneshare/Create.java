package io.kestra.plugin.microsoft365.oneshare;

import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import java.util.Map;
import com.microsoft.kiota.ApiException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.microsoft365.oneshare.models.ItemType;
import io.kestra.plugin.microsoft365.oneshare.models.OneShareFile;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create OneDrive/SharePoint file or folder",
    description = "Creates a file (with optional text content) or empty folder in a drive. Defaults parent to root and itemType to FILE. Requires Microsoft Graph permissions Files.ReadWrite.All and Sites.ReadWrite.All."
)
@Plugin(
    examples = {
        @Example(
            full = true,
            title = "Create a folder in OneDrive",
            code = """
                id: create_onedrive_folder
                namespace: company.team

                tasks:
                  - id: create
                    type: io.kestra.plugin.microsoft365.oneshare.Create
                    tenantId: "{{ secret('TENANT_ID') }}"
                    clientId: "{{ secret('CLIENT_ID') }}"
                    clientSecret: "{{ secret('CLIENT_SECRET') }}"
                    driveId: "b!abc123def456"
                    parentId: "root"
                    name: "new-folder"
                    itemType: FOLDER
                """
        ),
        @Example(
            full = true,
            title = "Create a text file with content",
            code = """
                id: create_text_file
                namespace: company.team

                tasks:
                  - id: create_file
                    type: io.kestra.plugin.microsoft365.oneshare.Create
                    tenantId: "{{ secret('TENANT_ID') }}"
                    clientId: "{{ secret('CLIENT_ID') }}"
                    clientSecret: "{{ secret('CLIENT_SECRET') }}"
                    driveId: "b!abc123def456"
                    parentId: "root"
                    name: "readme.txt"
                    content: "Hello World!"
                """
        )
    }
)
public class Create extends AbstractOneShareTask implements RunnableTask<Create.Output> {

    @Schema(
        title = "Parent folder ID",
        description = "Target folder ID; defaults to drive root"
    )
    @PluginProperty(group = "advanced")
    private Property<String> parentId;

    @Schema(
        title = "Item name",
        description = "Filename or folder name to create"
    )
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(
        title = "Item type",
        description = "FILE (default) creates a file; FOLDER creates a folder"
    )
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<ItemType> itemType = Property.ofValue(ItemType.FILE);

    @Schema(
        title = "File content",
        description = "UTF-8 text to write when creating a file; ignored for folders; empty value creates zero-byte file"
    )
    @PluginProperty(group = "advanced")
    private Property<String> content;

    @Override
    public Output run(RunContext runContext) throws Exception {
        GraphClient client = this.graphClient(runContext);
        String rDriveId = runContext.render(this.driveId).as(String.class).orElseThrow();
        String rParentId = runContext.render(this.parentId).as(String.class).orElse("root");
        String rName = runContext.render(this.name).as(String.class).orElseThrow();
        ItemType rItemType = runContext.render(this.itemType).as(ItemType.class).orElse(ItemType.FILE);
        String rContent = runContext.render(this.content).as(String.class).orElse(null);

        // Validate inputs
        if (rName == null || rName.trim().isEmpty()) {
            throw new IllegalArgumentException("File or folder name cannot be empty");
        }

        // Validate name doesn't contain invalid characters for OneDrive/SharePoint
        if (rName.matches(".*[<>:\"/\\\\|?*].*")) {
            throw new IllegalArgumentException("File or folder name contains invalid characters. " +
                "OneDrive/SharePoint names cannot contain: < > : \" / \\ | ? *");
        }

        runContext.logger().info("Creating a {} in drive '{}' with name '{}'", rItemType == ItemType.FOLDER ? "folder" : "file", rDriveId, rName);

        try {
            DriveItem result;
            if (rItemType == ItemType.FOLDER) {
                // Create a folder using POST /children with folder facet
                try {
                    result = createChild(client, rDriveId, rParentId, rName, "folder");
                } catch (ApiException e) {
                    if (e.getResponseStatusCode() == 404) {
                        throw new IllegalArgumentException(
                            String.format("Parent folder '%s' not found in drive '%s'. Please verify the parent ID exists.", 
                                rParentId, rDriveId), e);
                    } else if (e.getResponseStatusCode() == 409) {
                        throw new IllegalStateException(
                            String.format("A folder named '%s' already exists in the parent folder '%s'", 
                                rName, rParentId), e);
                    } else if (e.getResponseStatusCode() == 403) {
                        throw new IllegalStateException(
                            String.format("Permission denied. Insufficient permissions to create folder in drive '%s'", 
                                rDriveId), e);
                    }
                    throw new RuntimeException(
                        String.format("Failed to create folder '%s' in drive '%s': %s", 
                            rName, rDriveId, e.getMessage()), e);
                }
            } else {
                // For files with content, use PUT content endpoint (recommended approach)
                if (rContent != null && !rContent.isEmpty()) {
                    byte[] bytes = rContent.getBytes(StandardCharsets.UTF_8);
                    String itemPath = rParentId + ":/" + rName + ":";
                    
                    try {
                        var request = client.request(HttpMethod.PUT, "/drives/{}/items/{}/content", rDriveId, itemPath);
                        request.setStreamContent(new ByteArrayInputStream(bytes), "application/octet-stream");
                        result = client.send(request, DriveItem.class);
                    } catch (ApiException e) {
                        if (e.getResponseStatusCode() == 404) {
                            throw new IllegalArgumentException(
                                String.format("Parent folder '%s' not found in drive '%s'. Please verify the parent ID exists.", 
                                    rParentId, rDriveId), e);
                        } else if (e.getResponseStatusCode() == 403) {
                            throw new IllegalStateException(
                                String.format("Permission denied. Insufficient permissions to create file in drive '%s'", 
                                    rDriveId), e);
                        } else if (e.getResponseStatusCode() == 507) {
                            throw new IllegalStateException(
                                String.format("Insufficient storage. Drive '%s' does not have enough space", 
                                    rDriveId), e);
                        }
                        throw new RuntimeException(
                            String.format("Failed to create file '%s' with content in drive '%s': %s", 
                                rName, rDriveId, e.getMessage()), e);
                    }
                } else {
                    // For empty files, create using POST /children with file facet
                    try {
                        result = createChild(client, rDriveId, rParentId, rName, "file");
                    } catch (ApiException e) {
                        if (e.getResponseStatusCode() == 404) {
                            throw new IllegalArgumentException(
                                String.format("Parent folder '%s' not found in drive '%s'. Please verify the parent ID exists.", 
                                    rParentId, rDriveId), e);
                        } else if (e.getResponseStatusCode() == 409) {
                            throw new IllegalStateException(
                                String.format("A file named '%s' already exists in the parent folder '%s'", 
                                    rName, rParentId), e);
                        } else if (e.getResponseStatusCode() == 403) {
                            throw new IllegalStateException(
                                String.format("Permission denied. Insufficient permissions to create file in drive '%s'", 
                                    rDriveId), e);
                        }
                        throw new RuntimeException(
                            String.format("Failed to create empty file '%s' in drive '%s': %s", 
                                rName, rDriveId, e.getMessage()), e);
                    }
                }
            }

            if (result == null) {
                throw new IllegalStateException(
                    String.format("Failed to create %s '%s': No response received from Microsoft Graph API", 
                        rItemType == ItemType.FOLDER ? "folder" : "file", rName));
            }

            runContext.logger().info("Successfully created {} '{}' with ID: {}", 
                rItemType == ItemType.FOLDER ? "folder" : "file", rName, result.id());

            return Output.builder().file(OneShareFile.of(result)).build();
            
        } catch (ApiException e) {
            // Handle any uncaught ApiException
            runContext.logger().error("Microsoft Graph API error while creating {}: {}", 
                rItemType == ItemType.FOLDER ? "folder" : "file", e.getMessage(), e);
            
            if (e.getResponseStatusCode() == 401) {
                throw new IllegalStateException(
                    "Authentication failed. Please verify your credentials (tenantId, clientId, clientSecret)", e);
            } else if (e.getResponseStatusCode() == 429) {
                throw new IllegalStateException(
                    "Rate limit exceeded. Too many requests to Microsoft Graph API. Please retry after some time", e);
            } else if (e.getResponseStatusCode() == 503 || e.getResponseStatusCode() == 504) {
                throw new IllegalStateException(
                    "Microsoft Graph API is temporarily unavailable. Please retry after some time", e);
            }
            
            throw new RuntimeException(
                String.format("Failed to create %s '%s' in drive '%s': %s", 
                    rItemType == ItemType.FOLDER ? "folder" : "file", rName, rDriveId, e.getMessage()), e);
        } catch (IllegalArgumentException | IllegalStateException e) {
            // Re-throw our custom exceptions
            throw e;
        } catch (Exception e) {
            runContext.logger().error("Unexpected error while creating {}: {}", 
                rItemType == ItemType.FOLDER ? "folder" : "file", e.getMessage(), e);
            throw new RuntimeException(
                String.format("Unexpected error while creating %s '%s' in drive '%s': %s", 
                    rItemType == ItemType.FOLDER ? "folder" : "file", rName, rDriveId, e.getMessage()), e);
        }
    }

    private static DriveItem createChild(GraphClient client, String driveId, String parentId, String name, String facet) {
        var request = client.request(HttpMethod.POST, "/drives/{}/items/{}/children", driveId, parentId);
        var body = Map.of("@odata.type", "#microsoft.graph.driveItem", "name", name, facet, Map.of());
        return client.send(GraphClient.withBody(request, body), DriveItem.class);
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "Created item metadata"
        )
        private final OneShareFile file;
    }
}
