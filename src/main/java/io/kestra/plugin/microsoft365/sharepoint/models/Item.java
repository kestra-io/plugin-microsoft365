package io.kestra.plugin.microsoft365.sharepoint.models;

import io.kestra.plugin.microsoft365.graph.DriveItem;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Value;

import java.time.OffsetDateTime;

@Value
@Builder
public class Item {
    @Schema(
        title = "Item ID"
    )
    String id;

    @Schema(
        title = "Item name"
    )
    String name;

    @Schema(
        title = "Item size in bytes"
    )
    Long size;

    @Schema(
        title = "Creation time of the item"
    )
    OffsetDateTime createdDateTime;

    @Schema(
        title = "Last modified time of the item"
    )
    OffsetDateTime lastModifiedDateTime;

    @Schema(
        title = "Web URL of the item"
    )
    String webUrl;

    @Schema(
        title = "Whether the item is a folder"
    )
    Boolean isFolder;

    @Schema(
        title = "Whether the item is a file"
    )
    Boolean isFile;

    public static Item fromDriveItem(DriveItem driveItem) {
        return Item.builder()
            .id(driveItem.id())
            .name(driveItem.name())
            .size(driveItem.size())
            .createdDateTime(driveItem.createdDateTime())
            .lastModifiedDateTime(driveItem.lastModifiedDateTime())
            .webUrl(driveItem.webUrl())
            .isFolder(driveItem.folder() != null)
            .isFile(driveItem.file() != null)
            .build();
    }
}
