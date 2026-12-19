package br.api.universum.configserver.secrets;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.cloud.config.environment.PropertyValueDescriptor;

/** Resolve apenas as referências a secrets autorizadas, sem interpretar o conteúdo dos valores. */
public final class EnvironmentSecretResolver {

    private static final Pattern SECRET = Pattern.compile(
            "\\$\\{((?:DEV_|PROD_)[A-Z0-9_]+|REDIS_USERNAME|REDIS_PASSWORD)}");

    private final Map<String, Object> variables;

    public EnvironmentSecretResolver(Map<String, Object> variables) {
        this.variables = variables;
    }

    public Object resolve(Object value) {
        if (value instanceof PropertyValueDescriptor descriptor) {
            return new PropertyValueDescriptor(resolve(descriptor.getValue()), descriptor.getOrigin());
        }
        if (!(value instanceof String text)) {
            return value;
        }
        Matcher matcher = SECRET.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            Object variable = variables.get(name);
            if (!(variable instanceof String secret) || secret.isBlank()) {
                throw new IllegalStateException("Variável de ambiente obrigatória ausente ou vazia: " + name);
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(secret));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
