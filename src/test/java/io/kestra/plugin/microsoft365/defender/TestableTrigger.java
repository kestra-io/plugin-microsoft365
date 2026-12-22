package io.kestra.plugin.microsoft365.defender;

import io.kestra.plugin.microsoft365.GraphClient;
import io.kestra.core.runners.RunContext;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@NoArgsConstructor
public class TestableTrigger extends Trigger {
    @Override
    protected GraphClient graphClient(RunContext runContext) {
        return AbstractDefenderTest.wireMockClient();
    }
}
