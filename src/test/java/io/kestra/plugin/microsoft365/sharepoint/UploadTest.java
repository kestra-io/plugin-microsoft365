package io.kestra.plugin.microsoft365.sharepoint;

import com.microsoft.graph.core.models.UploadSession;
import io.kestra.plugin.microsoft365.GraphRedirect;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@KestraTest
class UploadTest {

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldUseSimpleUploadAtExactSizeLimit() throws Exception {
        wireMock.stubFor(put(anyUrl()).willReturn(okJson("{\"id\":\"boundary-file-id\"}")));
        var runContext = runContextFactory.of();

        // exactly 4,194,304 bytes, the resumable upload threshold
        var output = run(runContext, upload(runContext, 4 * 1024 * 1024));

        assertThat(output.getItemId(), is("boundary-file-id"));
        wireMock.verify(0, postRequestedFor(anyUrl()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}"})
    void shouldFailWhenNoUploadUrlIsReturned(String session) throws Exception {
        wireMock.stubFor(post(anyUrl()).willReturn(okJson(session)));
        var runContext = runContextFactory.of();
        var task = upload(runContext, 5 * 1024 * 1024);

        var exception = assertThrows(IllegalStateException.class, () -> run(runContext, task));

        assertThat(exception.getMessage(), containsString("no upload URL was returned"));
    }

    @Test
    void shouldFailWhenResumableUploadResultIsUnsuccessful() throws Exception {
        wireMock.stubFor(post(anyUrl()).willReturn(okJson("{\"uploadUrl\":\"https://contoso.sharepoint.com/upload\",\"expirationDateTime\":\"2099-01-01T00:00:00Z\",\"nextExpectedRanges\":[\"0-\"]}")));
        var runContext = runContextFactory.of();
        var task = spy(upload(runContext, 5 * 1024 * 1024));
        doReturn(null).when(task).performUpload(any());

        var exception = assertThrows(IllegalStateException.class, () -> run(runContext, task));

        assertThat(exception.getMessage(), containsString("did not complete successfully"));
    }

    private static Upload upload(RunContext runContext, int size) throws Exception {
        var from = runContext.storage().putFile(new ByteArrayInputStream(new byte[size]), "file.bin");
        return Upload.builder()
            .tenantId(Property.ofValue("t")).clientId(Property.ofValue("c")).clientSecret(Property.ofValue("s"))
            .siteId(Property.ofValue("s1")).driveId(Property.ofValue("d1"))
            .from(Property.ofValue(from.toString())).to(Property.ofValue("file.bin"))
            .build();
    }

    private static Upload.Output run(RunContext runContext, Upload task) throws Exception {
        try (var redirect = GraphRedirect.to(wireMock.baseUrl())) {
            return task.run(runContext);
        }
    }

    @Test
    void shouldRejectChunkSizeNotMultipleOf320KiB() throws Exception {
        // Given: chunkSize is validated before any Graph call is made, so no connection mocking is needed
        RunContext runContext = runContextFactory.of();
        URI fileUri = runContext.storage().putFile(new ByteArrayInputStream("small file content".getBytes()), "small.txt");

        Upload uploadTask = Upload.builder()
            .tenantId(Property.ofValue("test-tenant-id"))
            .clientId(Property.ofValue("test-client-id"))
            .clientSecret(Property.ofValue("test-client-secret"))
            .siteId(Property.ofValue("test-site-id"))
            .driveId(Property.ofValue("test-drive-id"))
            .from(Property.ofValue(fileUri.toString()))
            .to(Property.ofValue("small.txt"))
            .chunkSize(Property.ofValue(1_000L)) // not a multiple of 320 KiB (327,680 bytes)
            .build();

        // When / Then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> uploadTask.run(runContext));
        assertThat(exception.getMessage(), containsString("320 KiB"));
    }

    @Test
    void shouldRejectChunkSizeAboveMaximum() throws Exception {
        // Given: 192 * 320 KiB = exactly 60 MiB, a valid multiple of 320 KiB but the Graph limit is "less than 60 MiB"
        RunContext runContext = runContextFactory.of();
        URI fileUri = runContext.storage().putFile(new ByteArrayInputStream("small file content".getBytes()), "small.txt");

        Upload uploadTask = Upload.builder()
            .tenantId(Property.ofValue("test-tenant-id"))
            .clientId(Property.ofValue("test-client-id"))
            .clientSecret(Property.ofValue("test-client-secret"))
            .siteId(Property.ofValue("test-site-id"))
            .driveId(Property.ofValue("test-drive-id"))
            .from(Property.ofValue(fileUri.toString()))
            .to(Property.ofValue("small.txt"))
            .chunkSize(Property.ofValue(327_680L * 192)) // exactly 60 MiB: valid alignment, but the Graph limit is exclusive
            .build();

        // When / Then
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> uploadTask.run(runContext));
        assertThat(exception.getMessage(), containsString("60 MiB"));
    }

    @Test
    void shouldSendChunkedPutRequestsMatchingConfiguredChunkSize() throws Exception {
        // Given: a 2-chunk upload (655,360 bytes at a 320 KiB chunk size), served entirely by WireMock
        long chunkSize = 327_680L; // 320 KiB, the minimum valid chunk size
        long fileSize = chunkSize * 2;
        String uploadPath = "/upload-session/large-file";

        wireMock.stubFor(put(urlPathEqualTo(uploadPath))
            .withHeader("Content-Range", equalTo("bytes 0-327679/655360"))
            .willReturn(aResponse()
                .withStatus(202)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"nextExpectedRanges\":[\"327680-655359\"]}")));

        wireMock.stubFor(put(urlPathEqualTo(uploadPath))
            .withHeader("Content-Range", equalTo("bytes 327680-655359/655360"))
            .willReturn(aResponse()
                .withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"large-file-id\",\"name\":\"large-file.pdf\"," +
                    "\"webUrl\":\"https://contoso.sharepoint.com/large-file.pdf\",\"size\":655360}")));

        UploadSession uploadSession = new UploadSession();
        uploadSession.setUploadUrl(wireMock.baseUrl() + uploadPath);
        uploadSession.setNextExpectedRanges(List.of("0-" + (fileSize - 1)));
        uploadSession.setExpirationDateTime(OffsetDateTime.now().plusMinutes(10));

        RunContext runContext = runContextFactory.of();
        Upload uploadTask = Upload.builder().build();

        // When
        DriveItem result;
        try (InputStream fileStream = new ByteArrayInputStream(new byte[(int) fileSize])) {
            result = uploadTask.uploadInChunks(runContext, uploadSession, fileStream, fileSize, chunkSize);
        }

        // Then
        assertThat(result.id(), is("large-file-id"));
        assertThat(result.name(), is("large-file.pdf"));
        assertThat(result.size(), is(fileSize));

        wireMock.verify(2, putRequestedFor(urlPathEqualTo(uploadPath)));
        wireMock.verify(putRequestedFor(urlPathEqualTo(uploadPath))
            .withHeader("Content-Range", equalTo("bytes 0-327679/655360"))
            .withHeader("Content-Length", equalTo(String.valueOf(chunkSize))));
        wireMock.verify(putRequestedFor(urlPathEqualTo(uploadPath))
            .withHeader("Content-Range", equalTo("bytes 327680-655359/655360"))
            .withHeader("Content-Length", equalTo(String.valueOf(chunkSize))));
    }

    @Test
    void shouldDeleteUploadSessionWhenKilledBeforeTheTransferStarts() throws Exception {
        // Given: a kill() that lands before uploadInChunks runs, i.e. before the session is registered for teardown
        long chunkSize = 327_680L;
        long fileSize = chunkSize;
        String uploadPath = "/upload-session/killed-before-start";

        wireMock.stubFor(put(urlPathEqualTo(uploadPath))
            .willReturn(aResponse().withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"file-id\",\"name\":\"file.bin\",\"size\":327680}")));
        wireMock.stubFor(delete(urlPathEqualTo(uploadPath))
            .willReturn(aResponse().withStatus(204)));

        UploadSession uploadSession = new UploadSession();
        uploadSession.setUploadUrl(wireMock.baseUrl() + uploadPath);
        uploadSession.setNextExpectedRanges(List.of("0-" + (fileSize - 1)));
        uploadSession.setExpirationDateTime(OffsetDateTime.now().plusMinutes(10));

        RunContext runContext = runContextFactory.of();
        Upload uploadTask = Upload.builder().build();
        uploadTask.kill();

        // When / Then: the transfer never starts, and the session is cancelled anyway
        try (InputStream fileStream = new ByteArrayInputStream(new byte[(int) fileSize])) {
            InterruptedException exception = assertThrows(
                InterruptedException.class,
                () -> uploadTask.uploadInChunks(runContext, uploadSession, fileStream, fileSize, chunkSize)
            );
            assertThat(exception.getMessage(), containsString("killed before it started"));
        }

        wireMock.verify(1, deleteRequestedFor(urlPathEqualTo(uploadPath)));
        wireMock.verify(0, putRequestedFor(urlPathEqualTo(uploadPath)));
    }

    @Test
    void shouldDeleteUploadSessionOnKill() throws Exception {
        // Given: an upload session that completed but is still trackable on the server
        long chunkSize = 327_680L;
        long fileSize = chunkSize;
        String uploadPath = "/upload-session/kill-test";

        wireMock.stubFor(put(urlPathEqualTo(uploadPath))
            .willReturn(aResponse()
                .withStatus(201)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"file-id\",\"name\":\"file.bin\"," +
                    "\"webUrl\":\"https://contoso.sharepoint.com/file.bin\",\"size\":327680}")));
        wireMock.stubFor(delete(urlPathEqualTo(uploadPath))
            .willReturn(aResponse().withStatus(204)));

        UploadSession uploadSession = new UploadSession();
        uploadSession.setUploadUrl(wireMock.baseUrl() + uploadPath);
        uploadSession.setNextExpectedRanges(List.of("0-" + (fileSize - 1)));
        uploadSession.setExpirationDateTime(OffsetDateTime.now().plusMinutes(10));

        RunContext runContext = runContextFactory.of();
        Upload uploadTask = Upload.builder().build();

        try (InputStream fileStream = new ByteArrayInputStream(new byte[(int) fileSize])) {
            uploadTask.uploadInChunks(runContext, uploadSession, fileStream, fileSize, chunkSize);
        }

        // When
        uploadTask.kill();
        uploadTask.kill(); // idempotent: a second kill signal must not send a second DELETE

        // Then
        wireMock.verify(1, deleteRequestedFor(urlPathEqualTo(uploadPath)));
    }
}
