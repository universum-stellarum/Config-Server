package br.api.universum.configserver;

import static org.assertj.core.api.Assertions.assertThat;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.config.environment.Environment;
import org.springframework.cloud.config.server.environment.MultipleJGitEnvironmentRepository;
import org.springframework.cloud.config.server.environment.NativeEnvironmentRepository;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

/** Sobe o Config Server com os arquivos reais de configurations/ e senhas fictícias nas variáveis. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "DEV_IDENTITY_USERNAME=" + ConfigServerIntegrationTests.DEV_USERNAME,
        "DEV_IDENTITY_PASSWORD=" + ConfigServerIntegrationTests.DEV_POSTGRES,
        "DEV_IDENTITY_REDIS_USERNAME=" + ConfigServerIntegrationTests.DEV_REDIS_USERNAME,
        "DEV_IDENTITY_REDIS_PASSWORD=" + ConfigServerIntegrationTests.DEV_REDIS,
        "PROD_IDENTITY_USERNAME=" + ConfigServerIntegrationTests.PROD_USERNAME,
        "PROD_IDENTITY_PASSWORD=" + ConfigServerIntegrationTests.PROD_POSTGRES,
        "PROD_IDENTITY_REDIS_USERNAME=" + ConfigServerIntegrationTests.PROD_REDIS_USERNAME,
        "PROD_IDENTITY_REDIS_PASSWORD=" + ConfigServerIntegrationTests.PROD_REDIS})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class ConfigServerIntegrationTests {
    static final String DEV_USERNAME = "fictitious-dev-identity-username";
    static final String DEV_POSTGRES = "fictitious-dev-identity-password";
    static final String DEV_REDIS_USERNAME = "fictitious-dev-identity-redis-username";
    static final String DEV_REDIS = "fictitious-dev-identity-redis-password";
    static final String PROD_USERNAME = "fictitious-prod-identity-username";
    static final String PROD_POSTGRES = "fictitious-prod-identity-password";
    static final String PROD_REDIS_USERNAME = "fictitious-prod-identity-redis-username";
    static final String PROD_REDIS = "fictitious-prod-identity-redis-password";
    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort int port;
    @Autowired ApplicationContext context;

    @Test
    void usesTheOfficialNativeBackend() {
        assertThat(context.getBeansOfType(NativeEnvironmentRepository.class)).isNotEmpty();
        assertThat(context.getBeanNamesForType(MultipleJGitEnvironmentRepository.class)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"dev,development", "prod,production"})
    void servesIdentityWithSecretsFromEnvironmentVariables(String profile, String host) throws Exception {
        var response = get("/identity/" + profile);
        assertThat(response.statusCode()).isEqualTo(200);
        Map<String, Object> properties = merge(read(response));
        boolean dev = profile.equals("dev");
        assertThat(properties)
                .containsEntry("spring.datasource.username", dev ? DEV_USERNAME : PROD_USERNAME)
                .containsEntry("spring.datasource.password", dev ? DEV_POSTGRES : PROD_POSTGRES)
                .containsEntry("spring.data.redis.username", dev ? DEV_REDIS_USERNAME : PROD_REDIS_USERNAME)
                .containsEntry("spring.data.redis.password", dev ? DEV_REDIS : PROD_REDIS)
                // Isolamento no Redis por prefixo de chave, sem databases numerados.
                .containsEntry("spring.cache.redis.key-prefix", "identity:" + profile + ":")
                .containsEntry("spring.cache.redis.use-key-prefix", true)
                .doesNotContainKey("spring.data.redis.database")
                .containsEntry("spring.datasource.driver-class-name", "org.postgresql.Driver")
                // Emissor e público do identity vêm dos mesmos valores que todos usam para validar tokens.
                .containsEntry("app.jwt.issuer", "${spring.security.oauth2.resourceserver.jwt.issuer-uri}")
                .containsEntry("app.jwt.audience", "${spring.security.oauth2.resourceserver.jwt.audiences}")
                .containsEntry("universum.services.identity.url", "https://" + host + ".universum.api.br/identity")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.issuer-uri", "https://" + host + ".universum.api.br")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.audiences", "universum-api")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                        "https://" + host + ".universum.api.br/.well-known/jwks.json");
        // CORS é responsabilidade do gateway.
        assertThat(properties.keySet()).noneMatch(key -> key.startsWith("app.cors."));
        assertThat(response.body()).doesNotContain("${DEV_", "${PROD_");
    }

    @ParameterizedTest
    @CsvSource({"dev,development", "prod,production"})
    void servesGatewayAndKeepsItsOwnPlaceholdersForTheClient(String profile, String host) throws Exception {
        var response = get("/gateway/" + profile);
        assertThat(response.statusCode()).isEqualTo(200);
        Map<String, Object> properties = merge(read(response));
        assertThat(properties)
                .containsEntry("gateway.cors.allowed-origins", "https://" + host + ".universum.api.br")
                // O arquivo do gateway com perfil vence o valor comum de application-<perfil>.yaml.
                .containsEntry("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                        "${gateway.routes.identity}/.well-known/jwks.json")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.issuer-uri", "https://" + host + ".universum.api.br")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.audiences", "universum-api")
                // gateway.yaml, sem perfil, vale para os dois ambientes.
                .containsEntry("gateway.routes.identity", "http://identity:8080")
                .containsEntry("server.port", 8080)
                .doesNotContainKeys("gateway.security.public-post-paths", "gateway.security.jwt-audience");
        assertThat(properties.keySet()).noneMatch(key -> key.startsWith("spring.datasource."));
        assertThat(response.body()).doesNotContain(DEV_POSTGRES, PROD_POSTGRES, DEV_REDIS, PROD_REDIS);
    }

    @Test
    void eachEnvironmentReceivesOnlyItsOwnValues() throws Exception {
        // Nenhuma fonte da resposta, nem as de menor prioridade, traz valores do outro ambiente.
        for (String application : new String[] {"identity", "gateway", "unknown-service"}) {
            assertThat(get("/" + application + "/dev").body()).as(application)
                    .doesNotContain(PROD_USERNAME, PROD_POSTGRES, PROD_REDIS_USERNAME, PROD_REDIS,
                            "production.universum.api.br", "identity:prod:", "/antares\"");
            assertThat(get("/" + application + "/prod").body()).as(application)
                    .doesNotContain(DEV_USERNAME, DEV_POSTGRES, DEV_REDIS_USERNAME, DEV_REDIS,
                            "development.universum.api.br", "identity:dev:", "antares_dev");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void ignoresTheLabelClientsStillSend(String profile) throws Exception {
        var withoutLabel = merge(read(get("/identity/" + profile)));
        var withLabel = merge(read(get("/identity/" + profile + "/" + profile)));
        assertThat(withLabel).isEqualTo(withoutLabel);
    }

    @Test
    void unknownApplicationReceivesOnlyTheCommonConfiguration() throws Exception {
        var response = get("/unknown-service/dev");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(merge(read(response))).containsKey("universum.services.identity.url")
                .containsEntry("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                        "https://development.universum.api.br/.well-known/jwks.json")
                .doesNotContainKeys("spring.datasource.password", "spring.data.redis.password");
    }

    @Test
    void unknownProfilesReceiveNoEnvironmentValues() throws Exception {
        // Um perfil errado recebe só o que é comum: nem banco, nem secrets, nem endereços de ambiente.
        for (String profile : new String[] {"default", "test", "staging"}) {
            var response = get("/identity/" + profile);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(merge(read(response))).as(profile)
                    .containsEntry("spring.datasource.driver-class-name", "org.postgresql.Driver")
                    .doesNotContainKeys("spring.datasource.url", "spring.datasource.username",
                            "spring.datasource.password", "spring.data.redis.password",
                            "spring.security.oauth2.resourceserver.jwt.issuer-uri");
            assertThat(response.body()).as(profile).doesNotContain("${DEV_", "${PROD_", "universum.api.br/");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/encrypt/status", "/key", "/key/identity/dev"})
    void deniesEncryptionEndpoints(String path) throws Exception {
        assertThat(get(path).statusCode()).isEqualTo(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/encrypt", "/decrypt", "/identity/dev"})
    void deniesWrites(String path) throws Exception {
        assertThat(post(path).statusCode()).isEqualTo(403);
    }

    @Test
    void exposesHealth() throws Exception {
        var response = get("/actuator/health");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"status\":\"UP\"}");
    }

    @Test
    void doesNotLogSecrets(CapturedOutput output) throws Exception {
        assertThat(get("/identity/prod").statusCode()).isEqualTo(200);
        assertThat(output.getAll()).doesNotContain(PROD_POSTGRES, PROD_REDIS, PROD_USERNAME).doesNotContain("generated security password");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void realClientReceivesConfigurationAndSecretsFromTheServer(String profile) throws Exception {
        var result = runClient(profile, "http://127.0.0.1:" + port);
        assertThat(result.exitCode()).as("Veja o log do cliente em %s", result.log()).isZero();
        assertThat(Files.readString(result.log())).contains("CONFIG_CLIENT_OK application=identity profile=" + profile);
    }

    @Test
    void mandatoryImportStopsClientWhenServerIsUnavailable() throws Exception {
        int unavailablePort;
        try (var socket = new ServerSocket(0)) {
            unavailablePort = socket.getLocalPort();
        }
        var result = runClient("dev", "http://127.0.0.1:" + unavailablePort);
        assertThat(result.exitCode()).isNotZero();
        assertThat(Files.readString(result.log())).contains("ConfigClientFailFastException")
                .doesNotContain("CONFIG_CLIENT_OK");
    }

    private ClientResult runClient(String profile, String url) throws Exception {
        Path log = Files.createTempFile(Path.of("target"), "config-client-", ".log");
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        // Um cliente real não depende do Config Server, cujo postprocessor desabilita o próprio Config Client.
        classpath = java.util.Arrays.stream(classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)))
                .filter(entry -> !Path.of(entry).getFileName().toString().startsWith("spring-cloud-config-server-"))
                .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        var builder = new ProcessBuilder(javaExecutable, "-cp", classpath, "br.api.universum.configclient.ConfigClientProbe")
                .redirectErrorStream(true).redirectOutput(log.toFile());
        // O cliente não recebe nenhuma variável DEV_ ou PROD_: os secrets precisam vir do servidor.
        builder.environment().keySet().removeIf(name -> name.startsWith("DEV_") || name.startsWith("PROD_"));
        builder.environment().put("SPRING_APPLICATION_NAME", "identity");
        builder.environment().put("SPRING_PROFILES_ACTIVE", profile);
        builder.environment().put("SPRING_CONFIG_IMPORT", "configserver:" + url);
        // Como o identity e o gateway: perfil e label fixos no perfil ativo.
        builder.environment().put("SPRING_CLOUD_CONFIG_PROFILE", profile);
        builder.environment().put("SPRING_CLOUD_CONFIG_LABEL", profile);
        var process = builder.start();
        if (!process.waitFor(45, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Timeout do Config Client; veja " + log);
        }
        return new ClientResult(process.exitValue(), log);
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("fictitious-input"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private Environment read(HttpResponse<String> response) {
        return new JsonMapper().readValue(response.body(), Environment.class);
    }

    private Map<String, Object> merge(Environment environment) {
        Map<String, Object> properties = new HashMap<>();
        environment.getPropertySources().reversed().forEach(source ->
                source.getSource().forEach((key, value) -> properties.put(key.toString(), value)));
        return properties;
    }

    private record ClientResult(int exitCode, Path log) { }
}
