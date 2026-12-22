package io.kestra.plugin.microsoft365.oneshare;

import com.microsoft.kiota.HttpMethod;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import io.kestra.plugin.microsoft365.graph.Page;
import com.microsoft.kiota.ApiException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.microsoft365.oneshare.models.OneShareFile;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.ArrayList;
import java.util.Objects;
import java.util.stream.Collectors;
import io.kestra.core.models.annotations.PluginProperty;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List OneDrive/SharePoint folder items",
    description = "Lists children of a folder (defaults to drive root) and follows Graph pagination until all items are collected. Requires Microsoft Graph permissions Files.Read.All and Sites.Read.All."
)
@Plugin(
    examples = {
        @Example(
            full = true,
            title = "List files in OneDrive folder",
            code = """
                id: list_onedrive_files
                namespace: company.team

                tasks:
                  - id: list_files
                    type: io.kestra.plugin.microsoft365.oneshare.List
                    tenantId: "{{ secret('TENANT_ID') }}"
                    clientId: "{{ secret('CLIENT_ID') }}"
                    clientSecret: "{{ secret('CLIENT_SECRET') }}"
                    driveId: "b!abc123def456"
                    itemId: "root"
                """
        ),
        @Example(
            full = true,
            title = "List files in specific folder",
            code = """
                id: list_folder_contents
                namespace: company.team

                tasks:
                  - id: list_folder_files
                    type: io.kestra.plugin.microsoft365.oneshare.List
                    tenantId: "{{ secret('TENANT_ID') }}"
                    clientId: "{{ secret('CLIENT_ID') }}"
                    clientSecret: "{{ secret('CLIENT_SECRET') }}"
                    driveId: "b!abc123def456"
                    itemId: "01FOLDER123456789"
                """
        )
    }
)
public class List extends AbstractOneShareTask implements RunnableTask<List.Output> {

    @Schema(
        title = "Folder ID",
        description = "DriveItem ID of the folder to list; defaults to root"
    )
    @PluginProperty(group = "advanced")
    private Property<String> itemId;

    @Override
    public Output run(RunContext runContext) throws Exception {
        GraphClient client = this.graphClient(runContext);
        String rDriveId = runContext.render(this.driveId).as(String.class).orElseThrow();
        String rItemId = runContext.render(this.itemId).as(String.class).orElse(null);

        runContext.logger().info("Listing files in drive '{}' from item '{}'", rDriveId, rItemId);

        try {
            // Fetch first page
            Page<DriveItem> result;
            try {
                result = client.page(client.request(HttpMethod.GET, "/drives/{}/items/{}/children",
                    rDriveId, Objects.requireNonNullElse(rItemId, "root")), DriveItem.class);
            } catch (ApiException e) {
                if (e.getResponseStatusCode() == 404) {
                    throw new IllegalArgumentException(
                        String.format("Folder '%s' not found in drive '%s'. The folder may not exist or the ID is incorrect", 
                            rItemId != null ? rItemId : "root", rDriveId), e);
                } else if (e.getResponseStatusCode() == 403) {
                    throw new IllegalStateException(
                        String.format("Permission denied. Insufficient permissions to list files in drive '%s'", 
                            rDriveId), e);
                } else if (e.getResponseStatusCode() == 401) {
                    throw new IllegalStateException(
                        "Authentication failed. Please verify your credentials (tenantId, clientId, clientSecret)", e);
                } else if (e.getResponseStatusCode() == 400) {
                    throw new IllegalArgumentException(
                        String.format("Invalid request. Item '%s' may not be a folder or the request is malformed", 
                            rItemId != null ? rItemId : "root"), e);
                } else if (e.getResponseStatusCode() == 429) {
                    throw new IllegalStateException(
                        "Rate limit exceeded. Too many requests to Microsoft Graph API. Please retry after some time", e);
                } else if (e.getResponseStatusCode() == 503 || e.getResponseStatusCode() == 504) {
                    throw new IllegalStateException(
                        "Microsoft Graph API is temporarily unavailable. Please retry after some time", e);
                }
                
                throw new RuntimeException(
                    String.format("Failed to list files in drive '%s' from item '%s': %s", 
                        rDriveId, rItemId != null ? rItemId : "root", e.getMessage()), e);
            }

            if (result == null) {
                throw new IllegalStateException(
                    String.format("Failed to list files: No response received from Microsoft Graph API for drive '%s'", rDriveId));
            }

            // Collect all items from all pages
            java.util.List<DriveItem> allItems = new ArrayList<>();
            if (result.value() != null) {
                allItems.addAll(result.value());
            }

            // Paginate through all remaining pages
            String nextLink = result.nextLink();
            int pageCount = 1;
            
            while (nextLink != null) {
                runContext.logger().debug("Fetching page {} from nextLink", pageCount + 1);
                
                Page<DriveItem> nextPage;
                try {
                    nextPage = client.page(client.link(nextLink), DriveItem.class);
                } catch (ApiException e) {
                    runContext.logger().warn("Failed to fetch page {}: {}. Returning partial results", 
                        pageCount + 1, e.getMessage());
                    
                    if (e.getResponseStatusCode() == 429) {
                        throw new IllegalStateException(
                            String.format("Rate limit exceeded while fetching page %d. Retrieved %d items so far", 
                                pageCount + 1, allItems.size()), e);
                    } else if (e.getResponseStatusCode() == 503 || e.getResponseStatusCode() == 504) {
                        throw new IllegalStateException(
                            String.format("Microsoft Graph API became unavailable while fetching page %d. Retrieved %d items so far", 
                                pageCount + 1, allItems.size()), e);
                    }
                    
                    // For other errors during pagination, log and break (return partial results)
                    runContext.logger().error("Pagination error at page {}: {}. Returning {} items retrieved so far", 
                        pageCount + 1, e.getMessage(), allItems.size());
                    break;
                } catch (Exception e) {
                    runContext.logger().error("Unexpected error during pagination at page {}: {}. Returning {} items retrieved so far", 
                        pageCount + 1, e.getMessage(), allItems.size());
                    break;
                }
                
                if (nextPage != null && nextPage.value() != null) {
                    allItems.addAll(nextPage.value());
                    nextLink = nextPage.nextLink();
                    pageCount++;
                } else {
                    break;
                }
            }

            runContext.logger().info("Retrieved {} total items across {} pages", allItems.size(), pageCount);

            java.util.List<OneShareFile> files = allItems.stream()
                .map(OneShareFile::of)
                .collect(Collectors.toList());

            return Output.builder()
                .files(files)
                .count(files.size())
                .build();
                
        } catch (ApiException e) {
            // Handle any uncaught ApiException
            runContext.logger().error("Microsoft Graph API error while listing files: {}", e.getMessage(), e);
            throw new RuntimeException(
                String.format("Failed to list files in drive '%s': %s", rDriveId, e.getMessage()), e);
                
        } catch (IllegalArgumentException | IllegalStateException e) {
            // Re-throw our custom exceptions
            throw e;
        } catch (Exception e) {
            runContext.logger().error("Unexpected error while listing files: {}", e.getMessage(), e);
            throw new RuntimeException(
                String.format("Unexpected error while listing files in drive '%s': %s", 
                    rDriveId, e.getMessage()), e);
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(
            title = "List of files"
        )
        private final java.util.List<OneShareFile> files;

        @Schema(
            title = "Number of files"
        )
        private final int count;
    }
}
