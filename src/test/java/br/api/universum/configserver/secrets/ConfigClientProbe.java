package br.api.universum.configserver.secrets;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/** Cliente real executado sem as variáveis do servidor para verificar o import do Config Data. */
public class ConfigClientProbe {

    public static void main(String[] args) {
        String profile = args[0];
        SpringApplication application = new SpringApplication(ClientConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(
                "--spring.config.name=config-client-probe",
                "--spring.application.name=identity",
                "--spring.profiles.active=" + profile,
                "--spring.config.import=configserver:" + args[1],
                "--spring.cloud.config.profile=" + profile,
                "--spring.cloud.config.enabled=true",
                "--spring.main.banner-mode=off",
                "--logging.level.root=OFF")) {
            Environment environment = context.getEnvironment();
            require(environment, "spring.datasource.username", "identity_" + profile);
            require(environment, "spring.datasource.password", profile.equals("dev")
                    ? EnvironmentVariableRepositoryTest.DEV_PASSWORD : EnvironmentVariableRepositoryTest.PROD_PASSWORD);
            require(environment, "spring.data.redis.password", EnvironmentVariableRepositoryTest.REDIS_PASSWORD);
            require(environment, "app.jwt.issuer", environment.getRequiredProperty(
                    "spring.security.oauth2.resourceserver.jwt.issuer-uri"));
            System.out.println("CONFIG_CLIENT_OK");
        }
    }

    private static void require(Environment environment, String name, String expected) {
        if (!expected.equals(environment.getRequiredProperty(name))) {
            throw new IllegalStateException("Configuração divergente: " + name);
        }
    }

    public static class ClientConfiguration {
    }
}
