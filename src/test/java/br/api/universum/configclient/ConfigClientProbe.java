package br.api.universum.configclient;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/** Executado em outra JVM só com as variáveis de bootstrap de um serviço e sem nenhuma variável SECRET_. */
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class ConfigClientProbe {
    public static void main(String[] args) {
        var application = new SpringApplication(ConfigClientProbe.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        // O classpath de teste contém o application.yml do servidor; um cliente real tem seu próprio arquivo.
        application.setDefaultProperties(Map.of("spring.config.name", "client-probe"));
        try (var context = application.run(args)) {
            var environment = context.getEnvironment();
            String name = environment.getProperty("spring.application.name");
            String profile = environment.getProperty("spring.profiles.active");
            String expected = "fictitious-" + name + "-" + profile + "-postgres-password";
            if (!expected.equals(environment.getProperty("spring.datasource.password"))) {
                throw new IllegalStateException("O cliente não recebeu a senha do Postgres vinda do servidor");
            }
            if (!"fictitious-redis-password".equals(environment.getProperty("spring.data.redis.password"))) {
                throw new IllegalStateException("O cliente não recebeu a senha do Redis vinda do servidor");
            }
            if (environment.getProperty("universum.services.identity.url") == null) {
                throw new IllegalStateException("O cliente não recebeu a configuração comum");
            }
            // Placeholders entre arquivos diferentes são resolvidos pelo cliente, com todas as fontes empilhadas.
            String issuer = "https://" + (profile.equals("dev") ? "development" : "production") + ".universum.api.br";
            if (!issuer.equals(environment.getProperty("app.jwt.issuer"))
                    || !"universum-api".equals(environment.getProperty("app.jwt.audience"))) {
                throw new IllegalStateException("O cliente não resolveu o emissor e o público comuns");
            }
            if (!"org.postgresql.Driver".equals(environment.getProperty("spring.datasource.driver-class-name"))) {
                throw new IllegalStateException("O cliente não recebeu a configuração comum do serviço (identity.yaml)");
            }
            System.out.println("CONFIG_CLIENT_OK application=" + name + " profile=" + profile);
        }
    }
}
