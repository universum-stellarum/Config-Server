package br.api.universum.configserver.config;

import br.api.universum.configserver.secrets.EnvironmentSecretResolver;
import br.api.universum.configserver.secrets.EnvironmentVariableRepository;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.config.server.config.ConfigServerProperties;
import org.springframework.cloud.config.server.environment.NativeEnvironmentProperties;
import org.springframework.cloud.config.server.environment.NativeEnvironmentRepository;
import org.springframework.cloud.config.server.environment.NativeEnvironmentRepositoryFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.ConfigurableEnvironment;

@Configuration(proxyBeanMethods = false)
public class EnvironmentRepositoryConfiguration {

    @Bean
    @Primary
    NativeEnvironmentRepositoryFactory environmentVariableRepositoryFactory(
            ConfigurableEnvironment environment, ConfigServerProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        ObservationRegistry registry = observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP);
        EnvironmentSecretResolver resolver = new EnvironmentSecretResolver(environment.getSystemEnvironment());
        return new NativeEnvironmentRepositoryFactory(environment, properties, registry) {
            @Override
            public NativeEnvironmentRepository build(NativeEnvironmentProperties nativeProperties) {
                NativeEnvironmentRepository repository =
                        new EnvironmentVariableRepository(environment, nativeProperties, registry, resolver);
                if (properties.getDefaultLabel() != null) {
                    repository.setDefaultLabel(properties.getDefaultLabel());
                }
                return repository;
            }
        };
    }
}
