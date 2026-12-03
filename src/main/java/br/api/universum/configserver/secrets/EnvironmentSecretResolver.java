package br.api.universum.configserver.secrets;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.cloud.config.environment.Environment;
import org.springframework.cloud.config.environment.PropertySource;
import org.springframework.cloud.config.environment.PropertyValueDescriptor;
import org.springframework.cloud.config.server.encryption.EnvironmentEncryptor;
import org.springframework.core.env.PropertyResolver;
import org.springframework.stereotype.Component;

/**
 * Entrega os secrets sensíveis a partir das variáveis de ambiente do próprio Config Server.
 * <p>
 * Nos arquivos de {@code configurations/}, um valor como {@code ${DEV_IDENTITY_PASSWORD}} é trocado,
 * antes da resposta, pelo valor da variável {@code DEV_IDENTITY_PASSWORD} deste servidor. Só nomes que
 * começam pelo ambiente ({@code DEV_} ou {@code PROD_}) são resolvidos aqui: qualquer outro placeholder,
 * como {@code ${gateway.routes.identity}} ou {@code ${HOME}}, segue intacto para o cliente resolver.
 * Assim, um placeholder qualquer no YAML nunca expõe outras variáveis do container.
 * <p>
 * Usa o ponto de extensão oficial {@link EnvironmentEncryptor}, o mesmo dos valores {@code {cipher}}.
 * Se a variável não existir ou estiver vazia, a consulta falha em vez de entregar um valor vazio.
 */
@Component
public class EnvironmentSecretResolver implements EnvironmentEncryptor {

    private static final Pattern SECRET = Pattern.compile("\\$\\{((?:DEV|PROD)_[A-Z0-9_]+)}");

    private final PropertyResolver variables;

    public EnvironmentSecretResolver(org.springframework.core.env.Environment variables) {
        this.variables = variables;
    }

    @Override
    public Environment decrypt(Environment environment) {
        Environment result = new Environment(environment);
        for (PropertySource source : environment.getPropertySources()) {
            Map<Object, Object> values = new LinkedHashMap<>(source.getSource());
            values.replaceAll(this::resolve);
            result.add(new PropertySource(source.getName(), values));
        }
        return result;
    }

    private Object resolve(Object key, Object value) {
        if (value instanceof PropertyValueDescriptor descriptor) {
            return new PropertyValueDescriptor(resolve(key, descriptor.getValue()), descriptor.getOrigin());
        }
        if (!(value instanceof String text) || !text.contains("${")) {
            return value;
        }
        return SECRET.matcher(text).replaceAll(match -> Matcher.quoteReplacement(lookup(key, match.group(1))));
    }

    private String lookup(Object key, String name) {
        String value = variables.getProperty(name);
        if (value == null || value.isBlank()) {
            // Só o nome da variável vai para a mensagem, nunca um valor.
            throw new IllegalStateException(
                    "Variável de ambiente " + name + " não definida no Config Server (usada em " + key + ")");
        }
        return value;
    }
}
