package org.taniwha.agents;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class AgentConfigurationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ideAndDockerInheritTheSameOptInEnvironmentSettings(boolean docker) throws Exception {
        var properties = new Properties();
        try (var base = getClass().getResourceAsStream("/application.properties")) {
            properties.load(base);
        }
        if (docker) {
            try (var profile = getClass().getResourceAsStream("/application-docker.properties")) {
                properties.load(profile);
            }
        }
        var environment = new MockEnvironment();
        environment.getPropertySources().addLast(new PropertiesPropertySource("application", properties));
        assertThat(environment.getProperty("mediata.agents.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("mediata.agents.port", Integer.class)).isEqualTo(19099);
        assertThat(environment.getProperty("mediata.agents.timeout-seconds", Integer.class)).isEqualTo(30);

        new ApplicationContextRunner().withInitializer(context -> context.setEnvironment(environment))
                .withUserConfiguration(JadeDemoRuntime.class, ReadToolAdapter.class, AgentDemoController.class,
                        AgentInspectionService.class,DatasetSummaryService.class,SummaryToolAdapter.class)
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(JadeDemoRuntime.class)
                        .doesNotHaveBean(AgentInspectionService.class)
                        .doesNotHaveBean(DatasetSummaryService.class)
                        .doesNotHaveBean(SummaryToolAdapter.class)
                        .doesNotHaveBean(ReadToolAdapter.class)
                        .doesNotHaveBean(AgentDemoController.class));

        environment.setProperty("env.MEDIATA_AGENTS_ENABLED", "true");
        environment.setProperty("env.MEDIATA_AGENTS_PORT", "19199");
        environment.setProperty("env.MEDIATA_AGENTS_TIMEOUT_SECONDS", "45");
        assertThat(environment.getProperty("mediata.agents.enabled", Boolean.class)).isTrue();
        assertThat(environment.getProperty("mediata.agents.port", Integer.class)).isEqualTo(19199);
        assertThat(environment.getProperty("mediata.agents.timeout-seconds", Integer.class)).isEqualTo(45);
    }
}
