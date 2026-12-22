package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.OffsetDateTime;

/** A Teams chat or channel message, also used to read the id of a created chat. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatMessage(String id, OffsetDateTime createdDateTime) {
}
