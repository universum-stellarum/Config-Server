package br.api.universum.configserver.secrets;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvironmentSecretResolverTest {

    @Test
    void preservesLiteralSecretCharactersAndClientPlaceholders() {
        EnvironmentSecretResolver resolver = new EnvironmentSecretResolver(Map.of(
                "DEV_PASSWORD", "p$1\\# ${PROD_PASSWORD}",
                "REDIS_PASSWORD", "shared"));
        assertThat(resolver.resolve("prefix:${DEV_PASSWORD}:${REDIS_PASSWORD}"))
                .isEqualTo("prefix:p$1\\# ${PROD_PASSWORD}:shared");
        assertThat(resolver.resolve("${spring.datasource.url} ${HOME}"))
                .isEqualTo("${spring.datasource.url} ${HOME}");
        assertThat(resolver.resolve(true)).isEqualTo(true);
        assertThat(resolver.resolve(8080)).isEqualTo(8080);
    }

    @Test
    void rejectsMissingAndBlankVariablesWithoutIncludingValues() {
        for (Map<String, Object> variables : java.util.List.of(
                Map.<String, Object>of(), Map.<String, Object>of("DEV_PASSWORD", " "))) {
            EnvironmentSecretResolver resolver = new EnvironmentSecretResolver(variables);
            assertThatThrownBy(() -> resolver.resolve("${DEV_PASSWORD}"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Variável de ambiente obrigatória ausente ou vazia: DEV_PASSWORD");
        }
    }
}
