package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** A message attachment; {@code contentBytes} is only sent for file attachments. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Attachment(
    @JsonProperty("@odata.type") String odataType,
    String id,
    String name,
    String contentType,
    Integer size,
    Boolean isInline,
    byte[] contentBytes
) {
}
