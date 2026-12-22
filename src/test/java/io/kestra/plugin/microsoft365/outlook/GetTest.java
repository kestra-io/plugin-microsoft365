
package io.kestra.plugin.microsoft365.outlook;

import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.plugin.microsoft365.graph.Message;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.microsoft365.outlook.utils.GraphMailUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;

import io.kestra.core.junit.annotations.KestraTest;
import jakarta.inject.Inject;

@KestraTest
public class GetTest {

    @Mock
    private GraphClient graphClient;

    @Inject
    private RunContextFactory runContextFactory;

    private Get get;

    @BeforeEach
    void setUp() {
        get = Get.builder()
            .id("get-task-" + IdUtils.create())
            .type(Get.class.getName())
            .tenantId(Property.ofValue("test"))
            .clientId(Property.ofValue("test"))
            .clientSecret(Property.ofValue("test"))
            .messageId(Property.ofValue("123"))
            .build();
    }

    @Test
    void run() throws Exception {
        Get spy = Mockito.spy(get);
        Mockito.doReturn(graphClient).when(spy).createGraphClient(any());

        RunContext runContext = runContextFactory.of();

        var message = new Message("123", "Test Subject", null, null, new Message.Body(null, "Test Body"),
            null, null, null, null, null, null, null, null, null, null, null, null);

        try (MockedStatic<GraphMailUtils> utilities = Mockito.mockStatic(GraphMailUtils.class)) {
            utilities.when(() -> GraphMailUtils.fetchMessage(any(), any(), any())).thenReturn(message);

            Get.Output output = spy.run(runContext);

            assertThat(output.getMessage().getId(), is("123"));
            assertThat(output.getMessage().getSubject(), is("Test Subject"));
        }
    }
}
