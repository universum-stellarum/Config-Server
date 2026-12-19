package br.api.universum.configserver.secrets;

import br.api.universum.configserver.ConfigServerApplication;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import org.springframework.cloud.config.environment.EnvironmentMediaType;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.ServerSocket;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EnvironmentVariableRepositoryTest {

    static final String DEV_PASSWORD = "dev-$1\\# space";
    static final String PROD_PASSWORD = "prod-$2\\#";
    static final String REDIS_PASSWORD = "redis-$3\\#";

    @TempDir
    static Path temporaryDirectory;

    private static Process server;
    private static int port;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    static void startServerWithRealEnvironmentVariables() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Path output = temporaryDirectory.resolve("server.log");
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                ConfigServerApplication.class.getName(),
                "--server.address=127.0.0.1", "--server.port=" + port,
                "--spring.cloud.config.enabled=false");
        builder.environment().keySet().removeIf(name -> name.startsWith("DEV_") || name.startsWith("PROD_")
                || name.startsWith("REDIS_"));
        builder.environment().putAll(Map.of("DEV_IDENTITY_USERNAME", "identity_dev",
                            "DEV_IDENTITY_PASSWORD", DEV_PASSWORD,
                            "PROD_IDENTITY_USERNAME", "identity_prod",
                            "PROD_IDENTITY_PASSWORD", PROD_PASSWORD,
                            "DEV_CHECKING_ACCOUNT_USERNAME", "checking_dev",
                            "DEV_CHECKING_ACCOUNT_PASSWORD", "checking-password",
                            "REDIS_USERNAME", "default",
                            "REDIS_PASSWORD", REDIS_PASSWORD));
        server = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            HttpClient probe = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (server.isAlive() && System.nanoTime() < deadline) {
                try {
                    HttpResponse<Void> response = probe.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                            .timeout(Duration.ofSeconds(1)).GET().build(), HttpResponse.BodyHandlers.discarding());
                    if (response.statusCode() == 200) {
                        return;
                    }
                } catch (java.io.IOException ignored) {
                    // Aguarda o servidor terminar a inicialização.
                }
                Thread.sleep(100);
            }
            throw new IllegalStateException("Config Server não iniciou: " + Files.readString(output));
        } catch (Exception exception) {
            stopServer();
            throw exception;
        }
    }

    @AfterAll
    static void stopServer() throws InterruptedException {
        if (server != null) {
            server.destroyForcibly().waitFor();
        }
    }

    @Test
    void resolvesDevSecretsThroughOfficialHttpEndpointAndPreservesTypesAndReferences() throws Exception {
        HttpResponse<String> response = get("/identity/dev");
        assertThat(response.statusCode()).isEqualTo(200);
        DocumentContext json = JsonPath.parse(response.body());
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.username']"))
                .isEqualTo("identity_dev");
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.password']"))
                .isEqualTo(DEV_PASSWORD);
        assertThat((String) json.read("$.propertySources[0].source['spring.data.redis.password']"))
                .isEqualTo(REDIS_PASSWORD);
        assertThat((Boolean) json.read("$.propertySources[0].source['springdoc.api-docs.enabled']")).isTrue();
        assertThat((Integer) json.read("$.propertySources[2].source['server.port']")).isEqualTo(8080);
        assertThat((String) json.read("$.propertySources[2].source['app.jwt.issuer']"))
                .isEqualTo("${spring.security.oauth2.resourceserver.jwt.issuer-uri}");
        assertThat(response.body()).doesNotContain("identity_prod", "${DEV_", "${REDIS_");
    }

    @Test
    void keepsProdSecretsSeparate() throws Exception {
        HttpResponse<String> response = get("/identity/prod");
        assertThat(response.statusCode()).isEqualTo(200);
        DocumentContext json = JsonPath.parse(response.body());
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.password']"))
                .isEqualTo(PROD_PASSWORD);
        assertThat(response.body()).doesNotContain("identity_dev", "${PROD_", "${REDIS_");
    }

    @Test
    void resolvesCheckingAccountWithOnlyItsDevVariablesPresent() throws Exception {
        HttpResponse<String> response = get("/checking-account/dev");
        assertThat(response.statusCode()).isEqualTo(200);
        DocumentContext json = JsonPath.parse(response.body());
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.username']"))
                .isEqualTo("checking_dev");
        assertThat((String) json.read("$.propertySources[0].source['spring.data.redis.password']"))
                .isEqualTo(REDIS_PASSWORD);
    }

    @Test
    void failsOnlyTheRequestWhoseSecretsAreMissing() throws Exception {
        HttpResponse<String> response = get("/checking-account/prod");
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("checking-password", "identity_dev", "identity_prod");
        assertThat(get("/identity/dev").statusCode()).isEqualTo(200);
        assertThat(get("/gateway/prod").statusCode()).isEqualTo(200);
    }

    @Test
    void defaultProfileHasNoSecretsAndLabelsKeepNativeBehavior() throws Exception {
        HttpResponse<String> response = get("/identity/default");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("spring.datasource.password", DEV_PASSWORD, PROD_PASSWORD);
        assertThat(get("/identity/dev/dev").body()).isEqualTo(get("/identity/dev").body()
                .replace("\"label\":null", "\"label\":\"dev\""));
    }

    @Test
    void resolvesSecretsWhenOriginIsRequested() throws Exception {
        HttpResponse<String> response = get("/identity/dev", EnvironmentMediaType.V2_JSON);
        assertThat(response.statusCode()).isEqualTo(200);
        DocumentContext json = JsonPath.parse(response.body());
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.password'].value"))
                .isEqualTo(DEV_PASSWORD);
        assertThat((String) json.read("$.propertySources[0].source['spring.datasource.password'].origin"))
                .matches("\\d+:\\d+");
        assertThat((String) json.read("$.propertySources[0].name")).contains("identity-dev.yaml");
    }

    @Test
    void realConfigClientsReceiveSecretsWithoutServerEnvironmentVariables() throws Exception {
        for (String profile : java.util.List.of("dev", "prod")) {
            Path output = temporaryDirectory.resolve("client-" + profile + ".log");
            ProcessBuilder builder = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    ConfigClientProbe.class.getName(), profile, "http://127.0.0.1:" + port);
            builder.environment().keySet().removeIf(name -> name.startsWith("DEV_") || name.startsWith("PROD_")
                    || name.startsWith("REDIS_"));
            Process process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                assertThat(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).as(Files.readString(output)).isZero();
                assertThat(Files.readString(output)).contains("CONFIG_CLIENT_OK");
            } finally {
                process.destroyForcibly().waitFor();
            }
        }
        assertThat(Files.readString(temporaryDirectory.resolve("server.log")))
                .doesNotContain(DEV_PASSWORD, PROD_PASSWORD, REDIS_PASSWORD);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return get(path, "application/json");
    }

    private HttpResponse<String> get(String path, String mediaType) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + path);
        return client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                        .header("Accept", mediaType).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
