package io.kestra.plugin.microsoft365.oneshare.models;

import io.kestra.plugin.microsoft365.graph.DriveItem;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Builder;
import lombok.Getter;

import java.time.OffsetDateTime;
import java.util.Objects;

@Builder
@Getter
@JsonIgnoreProperties(ignoreUnknown = true)
public class OneShareFile {
    private String id;
    private String name;
    private String mimeType;
    private OffsetDateTime createdDateTime;
    private OffsetDateTime lastModifiedDateTime;
    private String webUrl;
    private Long size;
    private boolean isFolder;

    public static OneShareFile of(DriveItem driveItem) {
        Objects.requireNonNull(driveItem, "driveItem cannot be null");
        
        return OneShareFile.builder()
            .id(driveItem.id())
            .name(driveItem.name())
            .mimeType(driveItem.file() != null ? driveItem.file().mimeType() : null)
            .createdDateTime(driveItem.createdDateTime())
            .lastModifiedDateTime(driveItem.lastModifiedDateTime())
            .webUrl(driveItem.webUrl())
            .size(driveItem.size())
            .isFolder(driveItem.folder() != null)
            .build();
    }
}