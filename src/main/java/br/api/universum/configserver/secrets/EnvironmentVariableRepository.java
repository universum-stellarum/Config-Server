package br.api.universum.configserver.secrets;

import io.micrometer.observation.ObservationRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.cloud.config.environment.Environment;
import org.springframework.cloud.config.environment.PropertySource;
import org.springframework.cloud.config.server.environment.NativeEnvironmentProperties;
import org.springframework.cloud.config.server.environment.NativeEnvironmentRepository;
import org.springframework.core.env.ConfigurableEnvironment;

/** Mantém a seleção e a precedência do backend nativo e resolve os secrets depois da leitura. */
public final class EnvironmentVariableRepository extends NativeEnvironmentRepository {

    private final EnvironmentSecretResolver resolver;

    public EnvironmentVariableRepository(ConfigurableEnvironment environment, NativeEnvironmentProperties properties,
            ObservationRegistry observationRegistry, EnvironmentSecretResolver resolver) {
        super(environment, properties, observationRegistry);
        this.resolver = resolver;
    }

    @Override
    public Environment findOne(String application, String profile, String label, boolean includeOrigin) {
        Environment result = super.findOne(application, profile, label, includeOrigin);
        result.getPropertySources().replaceAll(source -> {
            Map<String, Object> values = new LinkedHashMap<>();
            source.getSource().forEach((key, value) -> values.put(key.toString(), resolver.resolve(value)));
            return new PropertySource(source.getName(), values);
        });
        return result;
    }
}
