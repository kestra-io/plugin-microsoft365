package io.kestra.plugin.microsoft365.graph;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.FileSerde;
import io.kestra.plugin.microsoft365.AbstractGraphConnection;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.util.List;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractGraphApiTask extends AbstractGraphConnection {

    @Schema(
        title = "Microsoft Graph API version",
        description = "`V1_0` (default, stable) or `BETA`. Beta APIs can change without notice and are not supported in production by Microsoft."
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "connection")
    protected Property<ApiVersion> apiVersion = Property.ofValue(ApiVersion.V1_0);

    @Schema(
        title = "Which failed requests are retried automatically",
        description = """
            THROTTLING_ONLY (default) - HTTP 429 is retried, after the `Retry-After` delay, for every method; HTTP 503 and 504 are retried only for `GET`. Graph rejects a throttled request before running it and reading twice is harmless, so a write never runs twice.
            TRANSIENT_ERRORS - HTTP 429, 503 and 504 are retried for every method. More resilient to Graph outages, but Graph can answer 503 or 504 after running the request: a non-idempotent write (e.g. a `POST` that creates a group, sends a message or adds a member) may then run twice. Use it for idempotent writes (`PUT`, most `PATCH` and `DELETE`).

            Applies to every HTTP call of the task, including the next pages of a collection, and, for `Batch`, to the `$batch` calls and to each request inside a batch.
            """
    )
    @NotNull
    @Builder.Default
    @PluginProperty(group = "advanced")
    protected Property<RetryMode> retryMode = Property.ofValue(RetryMode.THROTTLING_ONLY);

    protected GraphApiClient graphApi(RunContext runContext) throws IllegalVariableEvaluationException {
        return new GraphApiClient(graphClient(runContext), renderRetryMode(runContext));
    }

    protected RetryMode renderRetryMode(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(retryMode).as(RetryMode.class).orElse(RetryMode.THROTTLING_ONLY);
    }

    protected ApiVersion renderApiVersion(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(apiVersion).as(ApiVersion.class).orElse(ApiVersion.V1_0);
    }

    /**
     * Appends rows to an ION file, one row per line.
     * <p>
     * Rows are written one by one: {@code FileSerde.writeAll} closes its output once done, which would prevent
     * appending the following pages of a paginated collection.
     */
    static void appendIon(OutputStream output, List<?> rows) throws IOException {
        for (var row : rows) {
            FileSerde.write(output, row);
        }
    }

    static OutputStream ionWriter(File file) throws IOException {
        return new BufferedOutputStream(new FileOutputStream(file), FileSerde.BUFFER_SIZE);
    }

    static URI putFile(RunContext runContext, File file) throws IOException {
        return runContext.storage().putFile(file);
    }
}
