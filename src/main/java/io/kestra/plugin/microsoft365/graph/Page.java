package io.kestra.plugin.microsoft365.graph;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** One page of a Graph collection. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Page<T>(
    List<T> value,
    @JsonProperty("@odata.nextLink") String nextLink,
    @JsonProperty("@odata.deltaLink") String deltaLink
) {
}
