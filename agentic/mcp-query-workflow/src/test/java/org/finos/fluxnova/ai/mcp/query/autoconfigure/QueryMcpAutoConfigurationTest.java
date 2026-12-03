package org.finos.fluxnova.ai.mcp.query.autoconfigure;

import org.finos.fluxnova.ai.mcp.query.tools.*;
import org.finos.fluxnova.bpm.engine.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class QueryMcpAutoConfigurationTest {

    /** Services whose tools expose security-sensitive data (or have no engine authorization): off by default. */
    private static final List<Class<?>> OFF_BY_DEFAULT = List.of(
            AuthorizationQueryMcpTools.class,
            IdentityQueryMcpTools.class,
            FilterQueryMcpTools.class,
            CaseQueryMcpTools.class);

    private static final List<Class<?>> ON_BY_DEFAULT = List.of(
            RepositoryQueryMcpTools.class,
            RuntimeQueryMcpTools.class,
            TaskQueryMcpTools.class,
            HistoryQueryMcpTools.class,
            ExternalTaskQueryMcpTools.class,
            ManagementQueryMcpTools.class,
            XMLMcpTools.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(QueryMcpAutoConfiguration.class))
            .withBean(RepositoryService.class, () -> mock(RepositoryService.class))
            .withBean(RuntimeService.class, () -> mock(RuntimeService.class))
            .withBean(TaskService.class, () -> mock(TaskService.class))
            .withBean(HistoryService.class, () -> mock(HistoryService.class))
            .withBean(ExternalTaskService.class, () -> mock(ExternalTaskService.class))
            .withBean(AuthorizationService.class, () -> mock(AuthorizationService.class))
            .withBean(FilterService.class, () -> mock(FilterService.class))
            .withBean(CaseService.class, () -> mock(CaseService.class))
            .withBean(IdentityService.class, () -> mock(IdentityService.class))
            .withBean(ManagementService.class, () -> mock(ManagementService.class));

    @Test
    void securitySensitiveServicesAreDisabledByDefault() {
        runner.run(context -> {
            for (Class<?> type : OFF_BY_DEFAULT) {
                assertThat(context).doesNotHaveBean(type);
            }
        });
    }

    @Test
    void otherServicesAreEnabledByDefault() {
        runner.run(context -> {
            for (Class<?> type : ON_BY_DEFAULT) {
                assertThat(context).hasSingleBean(type);
            }
        });
    }

    @Test
    void securitySensitiveServicesCanBeEnabledExplicitly() {
        runner.withPropertyValues(
                        "fluxnova.mcp.query.tools.authorization.enabled=true",
                        "fluxnova.mcp.query.tools.identity.enabled=true",
                        "fluxnova.mcp.query.tools.filter.enabled=true",
                        "fluxnova.mcp.query.tools.case-service.enabled=true")
                .run(context -> {
                    for (Class<?> type : OFF_BY_DEFAULT) {
                        assertThat(context).hasSingleBean(type);
                    }
                });
    }

    @Test
    void variableValuesOmittedByDefault() {
        runner.run(context -> {
            assertThat(context.getBean(RuntimeQueryMcpTools.class).isVariableValuesEnabled()).isFalse();
            assertThat(context.getBean(HistoryQueryMcpTools.class).isVariableValuesEnabled()).isFalse();
        });
    }

    @Test
    void variableValuesCanBeEnabled() {
        runner.withPropertyValues("fluxnova.mcp.query.variable-values.enabled=true")
                .run(context -> {
                    assertThat(context.getBean(RuntimeQueryMcpTools.class).isVariableValuesEnabled()).isTrue();
                    assertThat(context.getBean(HistoryQueryMcpTools.class).isVariableValuesEnabled()).isTrue();
                });
    }

    @Test
    void defaultOnServiceCanBeDisabled() {
        runner.withPropertyValues("fluxnova.mcp.query.tools.history.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(HistoryQueryMcpTools.class);
                    assertThat(context).hasSingleBean(RepositoryQueryMcpTools.class);
                });
    }
}
