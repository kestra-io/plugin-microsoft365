package io.kestra.plugin.microsoft365.oneshare;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.microsoft.graph.core.requests.GraphClientFactory;
import com.microsoft.kiota.ApiExceptionBuilder;
import com.microsoft.kiota.authentication.AnonymousAuthenticationProvider;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.StatefulTriggerService;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.DriveItem;
import io.kestra.plugin.microsoft365.graph.Page;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@KestraTest
class TriggerPathScopeTest {
    private static final String DRIVE_ID = "test-drive";

    @RegisterExtension
    static WireMockExtension graph = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldAddressFolderFromDriveRootWhenDriveIdIsSet() throws Exception {
        graph.stubFor(get(anyUrl()).willReturn(okJson("{}")));

        triggerFor(IdUtils.create(), "/Documents/Reports").executeDeltaQuery(graphClient(), DRIVE_ID, null, "/Documents/Reports", null);

        graph.verify(getRequestedFor(urlEqualTo("/v1.0/drives/test-drive/items/root%3A%2FDocuments%2FReports%3A/delta()")));
    }

    @Test
    void shouldNormalizeFolderPathWhenSiteIdIsSet() throws Exception {
        graph.stubFor(get(anyUrl()).willReturn(okJson("{\"id\":\"test-drive\"}")));

        triggerFor(IdUtils.create(), "/Documents/Reports/").executeDeltaQuery(graphClient(), null, "test-site", "/Documents/Reports/", null);

        graph.verify(getRequestedFor(urlEqualTo("/v1.0/drives/test-drive/items/root%3A%2FDocuments%2FReports%3A/delta()")));
    }

    private static GraphClient graphClient() {
        return new GraphClient(new AnonymousAuthenticationProvider(), graph.baseUrl() + "/v1.0", GraphClientFactory.create().build());
    }

    @Test
    void shouldReuseStoredDeltaLinkWhenPathIsUnchanged() throws Exception {
        var triggerId = IdUtils.create();
        var trigger = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(context.getKey(), context.getValue());
        trigger.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(trigger, 2)).containsExactly(null, "https://delta-link/A");
    }

    @Test
    void shouldStartFreshDeltaQueryWhenPathChanges() throws Exception {
        var triggerId = IdUtils.create();
        var folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        var folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of()));
        folderB.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(folderB, 1)).containsExactly((String) null);
    }

    @Test
    void shouldReuseStoredDeltaLinkWhenPathDiffersOnlyByTrailingSlash() throws Exception {
        var triggerId = IdUtils.create();
        var withoutSlash = stubbedTrigger(triggerId, "/A", Map.of());
        var context = TestsUtils.mockTrigger(runContextFactory, withoutSlash);
        withoutSlash.evaluate(context.getKey(), context.getValue());

        var withSlash = stubbedTrigger(triggerId, "/A/", Map.of());
        withSlash.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(withSlash, 1)).containsExactly("https://delta-link/A");
    }

    @Test
    void shouldStartFreshDeltaQueryWhenDriveAndPathSplitDifferently() throws Exception {
        var triggerId = IdUtils.create();
        var first = stubbedTrigger(triggerId, "d:/a", "/b", Map.of());
        var context = TestsUtils.mockTrigger(runContextFactory, first);
        first.evaluate(context.getKey(), context.getValue());

        var second = stubbedTrigger(triggerId, "d", "/a:/b", Map.of());
        second.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(second, 1)).containsExactly((String) null);
    }

    @Test
    void shouldNotFireForExistingFilesWhenPathChanges() throws Exception {
        var triggerId = IdUtils.create();
        var folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of(file("file-in-a"))));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        var folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of(file("file-in-b"))));
        var execution = folderB.evaluate(context.getKey(), context.getValue());

        assertThat(execution).isEmpty();
    }

    @Test
    void shouldNotFireForExistingFilesWhenFirstSyncOfNewPathIsInterrupted() throws Exception {
        var triggerId = IdUtils.create();
        var folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of(file("file-in-a"))));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        var interrupted = triggerFailingOnSecondPage(triggerId, "/B", new RuntimeException("Graph unavailable"));
        interrupted.evaluate(context.getKey(), context.getValue());

        var folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of(file("file-in-b"), file("file-on-unfetched-page"))));
        var execution = folderB.evaluate(context.getKey(), context.getValue());

        assertThat(execution).isEmpty();
    }

    @Test
    void shouldNotFireForExistingFilesWhenFirstSyncOfNewPathRequiresResync() throws Exception {
        var triggerId = IdUtils.create();
        var folderA = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of(file("file-in-a"))));
        var context = TestsUtils.mockTrigger(runContextFactory, folderA);
        folderA.evaluate(context.getKey(), context.getValue());

        var resyncRequired = new ApiExceptionBuilder().withMessage("resyncRequired").withResponseStatusCode(410).build();
        var interrupted = triggerFailingOnSecondPage(triggerId, "/B", resyncRequired);
        interrupted.evaluate(context.getKey(), context.getValue());

        var folderB = stubbedTrigger(triggerId, "/B", Map.of("/B", List.of(file("file-in-b"), file("file-on-unfetched-page"))));
        var execution = folderB.evaluate(context.getKey(), context.getValue());

        assertThat(execution).isEmpty();
    }

    @Test
    void shouldClearExpiredDeltaLinkWhenScopeHasNoFiles() throws Exception {
        var triggerId = IdUtils.create();
        var trigger = stubbedTrigger(triggerId, "/A", Map.of());
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);
        trigger.evaluate(context.getKey(), context.getValue());

        var expired = spy(triggerFor(triggerId, "/A"));
        doThrow(new ApiExceptionBuilder().withMessage("resyncRequired").withResponseStatusCode(410).build())
            .when(expired).executeDeltaQuery(any(), any(), any(), any(), any());
        expired.evaluate(context.getKey(), context.getValue());

        var afterExpiry = stubbedTrigger(triggerId, "/A", Map.of());
        afterExpiry.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(afterExpiry, 1)).containsExactly((String) null);
    }

    @Test
    void shouldIgnoreDeltaLinkWhenStoredWithoutScope() throws Exception {
        var triggerId = IdUtils.create();
        var trigger = stubbedTrigger(triggerId, "/A", Map.of("/A", List.of()));
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);
        var legacyState = new HashMap<String, StatefulTriggerService.Entry>();
        legacyState.put("__graphDeltaLink", new StatefulTriggerService.Entry(
            "__graphDeltaLink", "https://drive-wide-delta-link", Instant.now(), Instant.now()));
        StatefulTriggerService.writeState(context.getKey().getRunContext(), stateKey(triggerId), legacyState, Optional.empty());

        trigger.evaluate(context.getKey(), context.getValue());

        assertThat(deltaLinksPassedTo(trigger, 1)).containsExactly((String) null);
    }

    private Trigger triggerFor(String triggerId, String path) {
        return triggerFor(triggerId, DRIVE_ID, path);
    }

    private Trigger triggerFor(String triggerId, String driveId, String path) {
        return Trigger.builder()
            .id(triggerId)
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue("mock-tenant"))
            .clientId(Property.ofValue("mock-client"))
            .clientSecret(Property.ofValue("mock-secret"))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue(path))
            .stateKey(Property.ofValue(stateKey(triggerId)))
            .build();
    }

    private Trigger stubbedTrigger(String triggerId, String path, Map<String, List<DriveItem>> filesByPath) throws Exception {
        return stubbedTrigger(triggerId, DRIVE_ID, path, filesByPath);
    }

    private Trigger stubbedTrigger(String triggerId, String driveId, String path, Map<String, List<DriveItem>> filesByPath) throws Exception {
        var trigger = spy(triggerFor(triggerId, driveId, path));
        doAnswer(invocation -> {
            String requestedPath = invocation.getArgument(3);
            return new Page<>(filesByPath.getOrDefault(requestedPath, List.of()), null, "https://delta-link%s".formatted(requestedPath));
        }).when(trigger).executeDeltaQuery(any(), any(), any(), any(), any());
        return trigger;
    }

    private Trigger triggerFailingOnSecondPage(String triggerId, String path, Exception failure) throws Exception {
        var trigger = spy(triggerFor(triggerId, path));
        doAnswer(invocation -> {
            return new Page<>(List.of(file("file-in-b")), "https://next-page%s".formatted(path), null);
        }).when(trigger).executeDeltaQuery(any(), any(), any(), any(), any());
        doThrow(failure).when(trigger).fetchDeltaByLink(any(), any());
        return trigger;
    }

    private static String stateKey(String triggerId) {
        return "oneshare-path-scope-%s".formatted(triggerId);
    }

    private static List<String> deltaLinksPassedTo(Trigger trigger, int calls) throws Exception {
        var deltaLink = ArgumentCaptor.forClass(String.class);
        verify(trigger, times(calls)).executeDeltaQuery(any(), any(), any(), any(), deltaLink.capture());
        return deltaLink.getAllValues();
    }

    private static DriveItem file(String id) {
        return new DriveItem(id, "%s.txt".formatted(id), null, "v1", null, OffsetDateTime.now(), null, new DriveItem.FileFacet(null), null, null, null);
    }
}
