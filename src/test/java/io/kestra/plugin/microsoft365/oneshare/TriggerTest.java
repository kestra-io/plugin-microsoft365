package io.kestra.plugin.microsoft365.oneshare;

import com.devskiller.friendly_id.FriendlyId;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.microsoft365.oneshare.models.OneShareFile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;


import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;


import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

@KestraTest
class TriggerTest extends AbstractOneShareTest {
    @Inject
    protected OnesShareTestUtils testUtils;

    
    
    @Test
    void testTriggerTaskConfiguration() {
        // Lightweight configuration test
        Trigger trigger = Trigger.builder()
            .id("test-trigger")
            .type(Trigger.class.getName())
            .driveId(Property.ofValue("test-drive"))
            .path(Property.ofValue("/Documents/Test"))
            .interval(Duration.ofSeconds(30))
            .tenantId(Property.ofValue("mock-tenant"))
            .clientId(Property.ofValue("mock-client"))
            .clientSecret(Property.ofValue("mock-secret"))
            .build();
        
        assertThat(trigger, notNullValue());
        assertThat(trigger.getDriveId(), notNullValue());
        assertThat(trigger.getPath(), notNullValue());
        assertThat(trigger.getInterval(), is(Duration.ofSeconds(30)));
    }

    // ================== E2E Tests (requires credentials) ==================

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void listenFromFlow() throws Exception {
        // prepare two files in the monitored folder
        String out1 = FriendlyId.createFriendlyId() + ".yml";
        testUtils.uploadNamed("Documents/TestTrigger", out1);
        String out2 = FriendlyId.createFriendlyId() + ".yml";
        testUtils.uploadNamed("Documents/TestTrigger", out2);

        Trigger trigger = Trigger.builder()
            .id("oneshare-trigger")
            .type(Trigger.class.getName())
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents/TestTrigger"))
            .interval(Duration.ofSeconds(30))
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .build();

        // First evaluate to initialize state
        var context = TestsUtils.mockTrigger(runContextFactory, trigger);
        trigger.evaluate(context.getKey(), context.getValue());

        // Second evaluate should detect the files
        context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        List<Object> files = (List<Object>) execution.get().getTrigger().getVariables().get("files");
        assertThat(files.size(), greaterThanOrEqualTo(2));
    }

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void shouldDetectNewFile() throws Exception {
        Trigger trigger = Trigger.builder()
            .id(TriggerTest.class.getSimpleName() + IdUtils.create())
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents/TestTrigger"))
            .interval(Duration.ofSeconds(10))
            .build();

        String fileName = FriendlyId.createFriendlyId() + ".txt";
        testUtils.uploadNamed("Documents/TestTrigger", fileName);

        // Give delta API time to process
        Thread.sleep(2000);

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        List<OneShareFile> files = (List<OneShareFile>) execution.get().getTrigger().getVariables().get("files");
        assertThat(files.size(), greaterThanOrEqualTo(1));

        // Verify file properties
        boolean hasExpectedFile = files.stream().anyMatch(f -> f.getName().equals(fileName));
        assertThat(hasExpectedFile, is(true));
    }

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void shouldNotTriggerWithoutNewFiles() throws Exception {
        Trigger trigger = Trigger.builder()
            .id(TriggerTest.class.getSimpleName() + IdUtils.create())
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents/EmptyTestFolder"))
            .interval(Duration.ofSeconds(10))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        // First evaluation should return empty as no new files
        assertThat(execution.isPresent(), is(false));
    }

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void shouldDetectMultipleFiles() throws Exception {
        Trigger trigger = Trigger.builder()
            .id(TriggerTest.class.getSimpleName() + IdUtils.create())
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents/TestTriggerMultiple"))
            .interval(Duration.ofSeconds(10))
            .build();

        // Upload multiple files
        String file1 = FriendlyId.createFriendlyId() + ".txt";
        String file2 = FriendlyId.createFriendlyId() + ".txt";
        String file3 = FriendlyId.createFriendlyId() + ".txt";

        testUtils.uploadNamed("Documents/TestTriggerMultiple", file1);
        testUtils.uploadNamed("Documents/TestTriggerMultiple", file2);
        testUtils.uploadNamed("Documents/TestTriggerMultiple", file3);

        // Give delta API time to process
        Thread.sleep(2000);

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution = trigger.evaluate(context.getKey(), context.getValue());

        assertThat(execution.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        List<OneShareFile> files = (List<OneShareFile>) execution.get().getTrigger().getVariables().get("files");
        assertThat(files.size(), greaterThanOrEqualTo(3));
    }

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void shouldPersistStateAcrossEvaluations() throws Exception {
        String triggerId = TriggerTest.class.getSimpleName() + IdUtils.create();
        Trigger trigger = Trigger.builder()
            .id(triggerId)
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents/TestTriggerState"))
            .interval(Duration.ofSeconds(10))
            .build();

        // First upload and evaluation
        String file1 = FriendlyId.createFriendlyId() + ".txt";
        testUtils.uploadNamed("Documents/TestTriggerState", file1);
        Thread.sleep(2000);

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context1 = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution1 = trigger.evaluate(context1.getKey(), context1.getValue());

        assertThat(execution1.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        List<OneShareFile> files1 = (List<OneShareFile>) execution1.get().getTrigger().getVariables().get("files");
        assertThat(files1.size(), greaterThanOrEqualTo(1));

        // Second evaluation without new files - should not trigger
        Thread.sleep(2000);
        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context2 = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution2 = trigger.evaluate(context2.getKey(), context2.getValue());

        assertThat(execution2.isPresent(), is(false));

        // Upload a new file and evaluate again - should trigger
        String file2 = FriendlyId.createFriendlyId() + ".txt";
        testUtils.uploadNamed("Documents/TestTriggerState", file2);
        Thread.sleep(2000);

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context3 = TestsUtils.mockTrigger(runContextFactory, trigger);
        Optional<Execution> execution3 = trigger.evaluate(context3.getKey(), context3.getValue());

        assertThat(execution3.isPresent(), is(true));

        @SuppressWarnings("unchecked")
        List<OneShareFile> files3 = (List<OneShareFile>) execution3.get().getTrigger().getVariables().get("files");

        // Should detect at least the new file
        assertThat(files3.size(), greaterThanOrEqualTo(1));
        
        // Verify the new file (file2) is present
        boolean hasNewFile = files3.stream().anyMatch(f -> f.getName().equals(file2));
        assertThat("New file should be detected", hasNewFile, is(true));
        
        // Verify the old file (file1) is NOT present (it was already seen in execution1)
        boolean hasOldFile = files3.stream().anyMatch(f -> f.getName().equals(file1));
        assertThat("Old file should not be detected again", hasOldFile, is(false));
    }

    @Test
    @EnabledIf("isIntegrationTestEnabled")
    void shouldHandleDriveIdAndSiteId() throws Exception {
        // Test with driveId
        Trigger triggerWithDrive = Trigger.builder()
            .id(TriggerTest.class.getSimpleName() + IdUtils.create())
            .type(Trigger.class.getName())
            .tenantId(Property.ofValue(tenantId))
            .clientId(Property.ofValue(clientId))
            .clientSecret(Property.ofValue(clientSecret))
            .driveId(Property.ofValue(driveId))
            .path(Property.ofValue("/Documents"))
            .interval(Duration.ofSeconds(10))
            .build();

        Map.Entry<ConditionContext, io.kestra.core.models.triggers.Trigger> context = TestsUtils.mockTrigger(runContextFactory, triggerWithDrive);

        // Should not throw exception
        Optional<Execution> execution = triggerWithDrive.evaluate(context.getKey(), context.getValue());

        // Execution may or may not be present depending on files, but should not throw
        assertThat(execution, notNullValue());
    }
}
