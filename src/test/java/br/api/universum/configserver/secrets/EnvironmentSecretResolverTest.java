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
            .withProperty("DEV_IDENTITY_PASSWORD", "s3cr$t\\value")
            .withProperty("PROD_IDENTITY_USERNAME", "antares_app")
            .withProperty("DEV_BLANK", "  ")
            .withProperty("HOME", "/tmp")
            .withProperty("SECRET_OLD", "leak");
    private final EnvironmentSecretResolver resolver = new EnvironmentSecretResolver(variables);

    @Test
    void replacesEnvironmentPrefixedPlaceholdersWithTheServerVariable() {
        var result = resolve(Map.of(
                "spring.datasource.password", "${DEV_IDENTITY_PASSWORD}",
                "spring.datasource.username", "${PROD_IDENTITY_USERNAME}"));
        assertThat(result).containsEntry("spring.datasource.password", "s3cr$t\\value")
                .containsEntry("spring.datasource.username", "antares_app");
    }

    @Test
    void replacesSecretsInsideLargerValues() {
        var result = resolve(Map.of("url", "redis://user:${DEV_IDENTITY_PASSWORD}@host:6379"));
        assertThat(result).containsEntry("url", "redis://user:s3cr$t\\value@host:6379");
    }

    @Test
    void leavesEveryOtherPlaceholderForTheClient() {
        var values = Map.<Object, Object>of(
                "jwk", "${gateway.routes.identity}/.well-known/jwks.json",
                "home", "${HOME}",
                "old", "${SECRET_OLD}",
                "lowercase", "${dev_identity_password}",
                "port", 8080);
        assertThat(resolve(values)).isEqualTo(values);
    }

    @Test
    void keepsTheOriginWhenRequested() {
        var descriptor = new PropertyValueDescriptor("${DEV_IDENTITY_PASSWORD}", "identity.yaml:10");
        var resolved = (PropertyValueDescriptor) resolve(Map.of("password", descriptor)).get("password");
        assertThat(resolved.getValue()).isEqualTo("s3cr$t\\value");
        assertThat(resolved.getOrigin()).isEqualTo("identity.yaml:10");
    }

    @Test
    void failsWhenTheVariableIsMissingOrBlankWithoutRevealingValues() {
        assertThatThrownBy(() -> resolve(Map.of("password", "${PROD_MISSING}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PROD_MISSING").hasMessageContaining("password");
        assertThatThrownBy(() -> resolve(Map.of("password", "${DEV_BLANK}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEV_BLANK");
    }

    @SuppressWarnings("unchecked")
    private Map<Object, Object> resolve(Map<?, ?> values) {
        var environment = new Environment("identity", "dev");
        environment.add(new PropertySource("identity.yaml", new LinkedHashMap<>(values)));
        return (Map<Object, Object>) resolver.decrypt(environment).getPropertySources().getFirst().getSource();
    }
}
