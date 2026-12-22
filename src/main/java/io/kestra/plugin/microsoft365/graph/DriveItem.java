package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.microsoft.kiota.serialization.Parsable;
import com.microsoft.kiota.serialization.ParseNode;
import com.microsoft.kiota.serialization.SerializationWriter;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.function.Consumer;

/** A drive item. {@link Parsable} only because {@code LargeFileUploadTask} requires it for the uploaded item. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DriveItem(
    String id,
    String name,
    Long size,
    String eTag,
    OffsetDateTime createdDateTime,
    OffsetDateTime lastModifiedDateTime,
    String webUrl,
    FileFacet file,
    Map<String, Object> folder,
    Map<String, Object> deleted,
    ParentReference parentReference
) implements Parsable {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileFacet(String mimeType) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ParentReference(String id) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Drive(String id, String name) {
    }

    public static DriveItem fromParseNode(ParseNode node) {
        var file = node.getChildNode("file");
        var mimeType = file == null ? null : file.getChildNode("mimeType");
        return new DriveItem(
            string(node, "id"),
            string(node, "name"),
            node.getChildNode("size") == null ? null : node.getChildNode("size").getLongValue(),
            string(node, "eTag"),
            date(node, "createdDateTime"),
            date(node, "lastModifiedDateTime"),
            string(node, "webUrl"),
            file == null ? null : new FileFacet(mimeType == null ? null : mimeType.getStringValue()),
            node.getChildNode("folder") == null ? null : Map.of(),
            null,
            null
        );
    }

    private static String string(ParseNode node, String name) {
        var child = node.getChildNode(name);
        return child == null ? null : child.getStringValue();
    }

    private static OffsetDateTime date(ParseNode node, String name) {
        var child = node.getChildNode(name);
        return child == null ? null : child.getOffsetDateTimeValue();
    }

    // Everything is read by fromParseNode, the factory
    @Override
    public Map<String, Consumer<ParseNode>> getFieldDeserializers() {
        return Map.of();
    }

    @Override
    public void serialize(SerializationWriter writer) {
        throw new UnsupportedOperationException("DriveItem is only read");
    }
}
