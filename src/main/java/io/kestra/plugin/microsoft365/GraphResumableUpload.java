package io.kestra.plugin.microsoft365;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.microsoft.graph.core.models.UploadResult;
import com.microsoft.graph.core.models.UploadSession;
import com.microsoft.graph.core.requests.BaseGraphRequestAdapter;
import com.microsoft.graph.core.tasks.LargeFileUploadTask;
import com.microsoft.kiota.HttpMethod;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.microsoft365.graph.DriveItem;

import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Microsoft Graph resumable upload session plumbing shared by the {@code oneshare} and {@code sharepoint}
 * Upload tasks: session creation, the chunked transfer, and killing a session so it is not orphaned server-side.
 *
 * <p>An instance holds the kill state of the one session its owning task created, so each task instance must own
 * its own instance and forward {@code kill()} to it.
 *
 * @see <a href="https://learn.microsoft.com/en-us/graph/api/driveitem-createuploadsession">driveItem: createUploadSession</a>
 */
public class GraphResumableUpload {
    static {
        GraphClient.registerSerializers();
    }

    /**
     * Runs the chunked transfer of an already-built {@link LargeFileUploadTask}. Tasks supply their own so they can
     * pass the retry count and progress callback they expose, and so tests can stub the transfer itself.
     */
    @FunctionalInterface
    public interface Transfer {
        UploadResult<DriveItem> execute(LargeFileUploadTask<DriveItem> task) throws Exception;
    }

    // Set once the upload session exists so kill() can free the remote resource; the transfer and kill() may run on different threads.
    private final AtomicReference<Runnable> killable = new AtomicReference<>();

    private final AtomicBoolean killed = new AtomicBoolean(false);

    /**
     * Creates an upload session for {@code itemPath}, requesting the given
     * <a href="https://learn.microsoft.com/en-us/graph/api/driveitem-createuploadsession#request-body">conflict behavior</a>
     * ({@code fail}, {@code replace} or {@code rename}).
     */
    public static UploadSession createSession(GraphClient client, String driveId, String itemPath, String conflictBehavior) {
        var request = client.request(HttpMethod.POST, "/drives/{}/items/{}/createUploadSession", driveId, itemPath);
        var body = Map.of("item", Map.of("@microsoft.graph.conflictBehavior", conflictBehavior));
        var created = client.send(GraphClient.withBody(request, body), CreatedSession.class);
        if (created == null || created.uploadUrl() == null) {
            return null;
        }

        var session = new UploadSession();
        session.setUploadUrl(created.uploadUrl());
        // these setters reject null, so an absent field stays unset
        Optional.ofNullable(created.expirationDateTime()).ifPresent(session::setExpirationDateTime);
        Optional.ofNullable(created.nextExpectedRanges()).ifPresent(session::setNextExpectedRanges);
        return session;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CreatedSession(String uploadUrl, OffsetDateTime expirationDateTime, List<String> nextExpectedRanges) {
    }

    /**
     * Uploads {@code fileStream} to the session's upload URL in {@code chunkSize} byte ranges, registering the session
     * for teardown by {@link #kill()} first. The chunk PUTs (and the session deletion on kill) go through {@code proxy}
     * when one is configured.
     */
    public DriveItem upload(RunContext runContext, ProxyConfiguration proxy, UploadSession uploadSession, InputStream fileStream,
                            long fileSize, long chunkSize, Transfer transfer) throws Exception {
        // Anonymous adapter on the upload URL: Graph rejects an Authorization header on the chunk PUTs. Without a proxy the SDK builds it from null.
        var requestAdapter = ProxySupport.render(runContext, proxy)
            .map(rProxy -> new BaseGraphRequestAdapter(new AnonymousAuthenticationProvider(), uploadSession.getUploadUrl(), ProxySupport.okHttpClient(rProxy)))
            .orElse(null);
        LargeFileUploadTask<DriveItem> largeFileUploadTask = new LargeFileUploadTask<>(
            requestAdapter,
            uploadSession,
            fileStream,
            fileSize,
            chunkSize,
            DriveItem::fromParseNode
        );

        // A kill() landing before the task exists would find killable empty, so re-check once it is set.
        killable.set(() -> {
            try {
                largeFileUploadTask.deleteSession();
            } catch (Exception e) {
                runContext.logger().warn("Failed to delete the Microsoft Graph upload session after kill: {}", e.getMessage(), e);
            }
        });
        if (killed.get()) {
            killable.get().run();
            throw new InterruptedException("Upload of '" + uploadSession.getUploadUrl() + "' was killed before it started");
        }

        var result = transfer.execute(largeFileUploadTask);
        if (result == null || !result.isUploadSuccessful() || result.itemResponse == null) {
            throw new IllegalStateException("Resumable upload did not complete successfully via the Microsoft Graph API");
        }

        return result.itemResponse;
    }

    /**
     * Cancels the upload session, if one was created, by sending a DELETE to its upload URL. Idempotent: only the
     * first call reaches Graph.
     */
    public void kill() {
        if (killed.compareAndSet(false, true)) {
            Optional.ofNullable(killable.get()).ifPresent(Runnable::run);
        }
    }
}
