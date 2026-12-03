package br.api.universum.configserver.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.config.environment.Environment;
import org.springframework.cloud.config.environment.PropertySource;
import org.springframework.cloud.config.environment.PropertyValueDescriptor;
import org.springframework.mock.env.MockEnvironment;

class EnvironmentSecretResolverTest {
    private final MockEnvironment variables = new MockEnvironment()
            .withProperty("SECRET_DB_PASSWORD", "s3cr$t\\value")
            .withProperty("SECRET_BLANK", "  ")
            .withProperty("NOT_A_SECRET", "leak");
    private final EnvironmentSecretResolver resolver = new EnvironmentSecretResolver(variables);

    @Test
    void replacesSecretPlaceholdersWithTheServerVariable() {
        var result = resolve(Map.of("spring.datasource.password", "${SECRET_DB_PASSWORD}"));
        assertThat(result).containsEntry("spring.datasource.password", "s3cr$t\\value");
    }

    @Test
    void replacesSecretsInsideLargerValues() {
        var result = resolve(Map.of("url", "redis://default:${SECRET_DB_PASSWORD}@host:6379"));
        assertThat(result).containsEntry("url", "redis://default:s3cr$t\\value@host:6379");
    }

    @Test
    void leavesEveryOtherPlaceholderForTheClient() {
        var values = Map.<Object, Object>of(
                "jwk", "${gateway.routes.identity}/.well-known/jwks.json",
                "other", "${NOT_A_SECRET}",
                "port", 8080);
        assertThat(resolve(values)).isEqualTo(values);
    }

    @Test
    void keepsTheOriginWhenRequested() {
        var descriptor = new PropertyValueDescriptor("${SECRET_DB_PASSWORD}", "identity-dev.yaml:10");
        var resolved = (PropertyValueDescriptor) resolve(Map.of("password", descriptor)).get("password");
        assertThat(resolved.getValue()).isEqualTo("s3cr$t\\value");
        assertThat(resolved.getOrigin()).isEqualTo("identity-dev.yaml:10");
    }

    @Test
    void failsWhenTheVariableIsMissingOrBlankWithoutRevealingValues() {
        assertThatThrownBy(() -> resolve(Map.of("password", "${SECRET_MISSING}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SECRET_MISSING").hasMessageContaining("password");
        assertThatThrownBy(() -> resolve(Map.of("password", "${SECRET_BLANK}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SECRET_BLANK");
    }

    @SuppressWarnings("unchecked")
    private Map<Object, Object> resolve(Map<?, ?> values) {
        var environment = new Environment("identity", "dev");
        environment.add(new PropertySource("identity-dev.yaml", new LinkedHashMap<>(values)));
        return (Map<Object, Object>) resolver.decrypt(environment).getPropertySources().getFirst().getSource();
    }
}
