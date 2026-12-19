# Aldebaran

> **Aldebaran** é uma gigante laranja que fica a cerca de 65 anos-luz da Terra. Seu nome vem
> do árabe *al-Dabarān*, "o seguidor": ela parece seguir o aglomerado das Plêiades pelo céu.
> Apesar disso, não faz parte do aglomerado das Híades, com o qual costuma ser confundida,
> e é uma das estrelas mais brilhantes da constelação de Touro.

Um Spring Cloud Config Server para estudos: **uma instância**, com as configurações dos
microserviços nos perfis `dev` e `prod` guardadas no próprio projeto. Os secrets sensíveis vêm
de variáveis de ambiente do servidor. Nenhuma porta é publicada no host: só os containers das
redes `universum-dev` e `universum-prod` alcançam o servidor, pelo alias `config-server`.

Java 21 · Spring Boot 4.1.2 · Spring Cloud 2025.1.4 (Config 5.0.6) · Maven · Docker Compose.
As versões são gerenciadas pelo parent do Boot e pelo BOM do Cloud, mantendo a verificação de compatibilidade.

## Como funciona

```text
microserviços Docker
             │
             │ HTTP pela rede do ambiente — /identity/dev ou /identity/prod
             ▼
     Aldebaran :8888 ── lê ──► src/main/resources/configurations/*.yaml (dentro do jar)
             │
             └──── troca ${DEV_*} e ${PROD_*} pelas variáveis de ambiente do container
```

O Config Server expõe configurações através dos controllers oficiais do Spring, com o backend
oficial **native**: os YAMLs ficam em `src/main/resources/configurations` e vão dentro do jar.
Não há repositório Git de configurações, clone nem token.

O servidor atende DEV e PROD simultaneamente. O cliente informa a aplicação e o perfil no
pedido, e o Spring Cloud Config escolhe os arquivos e aplica a precedência.

O código de produção tem somente:

```text
src/main/java/br/api/universum/configserver/
├── ConfigServerApplication.java
├── config/
│   ├── SecurityConfiguration.java
│   └── EnvironmentRepositoryConfiguration.java
├── secrets/
│   ├── EnvironmentVariableRepository.java
│   └── EnvironmentSecretResolver.java
└── logging/RequestLogFilter.java
src/main/resources/application.yml
src/main/resources/configurations/           # configurações dos microserviços
src/test/java/                               # integração real com HTTP e Config Client
Dockerfile
compose.yml
docker/healthcheck.sh
.env.example
```

Dependências de produção: `spring-cloud-config-server`, `spring-boot-starter-security`
e `spring-boot-starter-actuator`. Nos testes: `spring-boot-starter-test` e
`spring-cloud-starter-config`. Não há banco, armazenamento externo nem serviço de segredos.

## 1. As configurações dos serviços

Os arquivos ficam em `src/main/resources/configurations`, três por serviço: o arquivo sem perfil
tem só o que é **igual nos dois ambientes**, e `-dev` e `-prod` têm o que muda em cada um:

```text
application.yaml         # comum a todos os serviços e ambientes: público dos tokens
application-dev.yaml     # validação do JWT e endereços públicos de dev
application-prod.yaml    # o mesmo em produção
gateway.yaml             # comum ao gateway: porta, timeouts e rotas internas
gateway-dev.yaml         # JWKS pela rede interna e CORS de dev
gateway-prod.yaml
identity.yaml            # comum ao identity: porta, JPA, Flyway, host do Redis
identity-dev.yaml        # banco, usuários, senhas e prefixo do Redis de dev
identity-prod.yaml
```

Para `/identity/prod`, o servidor devolve quatro arquivos, do mais prioritário para o menos:
`identity-prod.yaml`, `application-prod.yaml`, `identity.yaml` e `application.yaml`. O cliente
empilha os arquivos e, para cada chave, usa o primeiro que a tiver: chaves diferentes se
complementam, e a mesma chave em dois arquivos fica com o de maior prioridade. Placeholders entre
arquivos, como `app.jwt.issuer: ${spring.security.oauth2.resourceserver.jwt.issuer-uri}`, são
resolvidos pelo cliente com tudo empilhado.

Cada ambiente recebe só os próprios valores: a resposta de prod não traz nada de dev, e a de dev
nada de prod. Um perfil errado ou ausente recebe só o que é comum, sem banco nem secrets, e o
serviço não sobe.

Atenção à ordem: `application-<perfil>.yaml` vence `<serviço>.yaml`. Se um serviço precisa trocar
um valor comum que muda por ambiente, a troca fica em `<serviço>-dev.yaml` e
`<serviço>-prod.yaml`. É o caso do `jwk-set-uri` do gateway, que usa a rede interna. Listas YAML
não se combinam item a item: vale a lista inteira do arquivo de maior prioridade.

Um serviço novo ganha `<nome>.yaml` com o que é comum e `<nome>-dev.yaml` e `<nome>-prod.yaml`
com o que muda. Para validar os access tokens, ele não precisa de nenhum valor próprio: basta
ativar o resource server JWT do Spring Boot, que lê `spring.security.oauth2.resourceserver.jwt.*`
de `application*.yaml`.
Para mudar uma configuração, edite o arquivo, faça commit e implante de novo: os arquivos vão
dentro da imagem. Depois reinicie os serviços afetados para que leiam os valores novos.

`accept-empty=false` retorna 404 quando nenhum arquivo combina com o pedido. Um nome
desconhecido recebe só os arquivos `application*.yaml`, e um perfil desconhecido, como `default`,
recebe só os arquivos sem perfil; este é o comportamento oficial.
Os clientes ainda enviam um label (`dev` ou `prod`), herdado da época das branches.
Com `add-label-locations=false`, o servidor ignora esse valor.

### Secrets sensíveis

Os YAMLs têm todas as configurações, **menos os secrets sensíveis**: usuários e senhas. No lugar
deles fica uma referência a uma variável de ambiente do Config Server, com o ambiente na frente
do nome:

```yaml
spring:
  datasource:
    username: ${DEV_IDENTITY_USERNAME}
    password: ${DEV_IDENTITY_PASSWORD}
```

Antes de responder, o servidor troca cada `${DEV_...}` e `${PROD_...}` pelo valor da variável de
mesmo nome, além de `${REDIS_USERNAME}` e `${REDIS_PASSWORD}`, compartilhadas pelos serviços.
O cliente recebe o valor pronto e não precisa de nenhuma dessas variáveis. Isso é
feito por `EnvironmentVariableRepository` e `EnvironmentSecretResolver`: o backend nativo lê os
YAMLs e o resolvedor substitui as variáveis diretamente. Não há etapa de criptografia ou
descriptografia; o processamento de criptografia do Config Server fica desativado.

O endpoint JSON oficial, sozinho, preserva os placeholders para o cliente resolver. A fábrica
`EnvironmentRepositoryConfiguration` seleciona a extensão do backend nativo que faz a substituição
dos secrets antes da resposta, mantendo a ordem dos arquivos e os tipos dos valores.

Cada acesso gera um log simples com método HTTP, caminho e status. Os valores das variáveis,
headers, query string e corpos das requisições e respostas não são registrados.

- Só nomes que começam com `DEV_` ou `PROD_`, além de `REDIS_USERNAME` e `REDIS_PASSWORD`,
  são resolvidos no servidor. Qualquer outro
  placeholder, como `${gateway.routes.identity}` ou `${HOME}`, segue intacto para o cliente
  resolver; assim um placeholder no YAML nunca expõe outras variáveis do container.
- Se a variável não existir ou estiver vazia, a consulta daquele serviço falha com 500.
  A exceção identifica somente o nome da variável; a resposta HTTP não expõe a mensagem nem valores.
- Cada resposta usa só as variáveis do próprio ambiente: `/identity/dev` não depende das
  variáveis `PROD_`, e vice-versa.

Secrets atuais, no formato `<AMBIENTE>_<SERVIÇO>_<CAMPO>`:

| Variável | Usada em |
| --- | --- |
| `DEV_IDENTITY_USERNAME`, `DEV_IDENTITY_PASSWORD` | `identity-dev.yaml`, Oracle de dev |
| `PROD_IDENTITY_USERNAME`, `PROD_IDENTITY_PASSWORD` | `identity-prod.yaml`, Oracle de prod |
| `DEV_CHECKING_ACCOUNT_USERNAME`, `DEV_CHECKING_ACCOUNT_PASSWORD` | `checking-account-dev.yaml`, Postgres de dev |
| `PROD_CHECKING_ACCOUNT_USERNAME`, `PROD_CHECKING_ACCOUNT_PASSWORD` | `checking-account-prod.yaml`, Postgres de prod |
| `REDIS_USERNAME`, `REDIS_PASSWORD` | Redis do identity e checking-account, em ambos os ambientes |

Para um secret novo, use `${DEV_<SERVIÇO>_<CAMPO>}` no `<serviço>-dev.yaml` e
`${PROD_<SERVIÇO>_<CAMPO>}` no `<serviço>-prod.yaml`, e adicione as variáveis ao `compose.yml`,
ao `.env.example`, a esta tabela e às variáveis de ambiente do deploy.

### Redis: um prefixo por serviço e ambiente

Os serviços não usam databases numerados do Redis: eles não isolam nada (qualquer conexão
troca de database com `SELECT`) e não existem no Redis Cluster. Cada serviço e ambiente usa um
prefixo de chave próprio, definido no seu YAML:

```yaml
spring:
  cache:
    redis:
      key-prefix: "identity:dev:"     # em identity-dev.yaml; identity:prod: em identity-prod.yaml
```

O prefixo vale para o cache do Spring (`@Cacheable`). Se o serviço usar `RedisTemplate`
diretamente, ele mesmo precisa aplicar o prefixo às chaves.

Todos os serviços usam as mesmas credenciais do Redis: em `REDIS_USERNAME`, use `default`,
e em `REDIS_PASSWORD`, a senha do Redis. O prefixo separa as
chaves, mas não impede o acesso: com a senha, um serviço alcança as chaves dos outros.

O cache tem TTL (`spring.cache.redis.time-to-live`): o Redis só descarta chaves com TTL quando a
memória enche, e assim o cache nunca disputa espaço com dados persistentes.

### Bancos

Postgres e Redis são acessados pelos aliases `postgresql-18` e `redis` da rede Docker `database`,
nas portas padrão; por isso as URLs não têm porta. Um serviço que usa banco precisa estar
nessa rede.

## 2. Configure as variáveis do Aldebaran

Copie `.env.example` para `.env` local ou preencha as variáveis de ambiente do deploy.

| Variável | Uso |
| --- | --- |
| `DEV_*`, `PROD_*` | Secrets dos bancos dos serviços; veja a tabela acima |
| `REDIS_USERNAME`, `REDIS_PASSWORD` | Credenciais compartilhadas do Redis |

A porta é fixa: `8888`.
Nunca versione o `.env`.
Valores com caracteres especiais devem usar aspas simples no formato dotenv.
O Compose usa `environment:` para encaminhar explicitamente cada variável; um arquivo
`.env` ao lado do Compose, sozinho, não injeta tudo no processo.

## 3. Implante uma instância

As redes dos ambientes são externas e precisam existir antes do deploy:

```bash
docker network create universum-dev
docker network create universum-prod
```

Faça o deploy de **uma** instância, a partir de `compose.yml`, com build e as variáveis acima.
Não configure domínio nem proxy público. Para reproduzir manualmente:

```bash
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

Para construir apenas a imagem: `docker build -t config-server:local .`.

O container usa só `expose: 8888` e entra nas duas redes com o alias `config-server`.
A imagem final usa JRE 21 e UID/GID 10001. O Compose mantém restart policy, health check,
filesystem somente leitura, capabilities removidas e ausência de privilégios.

## 4. Teste pela rede do ambiente

O servidor só é alcançável de dentro das redes. Teste com um container temporário:

```bash
docker run --rm --network universum-dev curlimages/curl   --fail --connect-timeout 5 http://config-server:8888/actuator/health
docker run --rm --network universum-dev curlimages/curl   --fail --connect-timeout 5 http://config-server:8888/gateway/dev
```

Repita com `universum-prod`. Lembre que `/identity/dev` devolve as senhas em texto claro:
consulte em terminal privado.

## 5. Configure os clientes

No microserviço, adicione `org.springframework.cloud:spring-cloud-starter-config`
e o BOM Cloud compatível com seu Spring Boot. Não adicione a dependência de **servidor** ao cliente.

O cliente informa nome, perfil e endereço do servidor, e fixa o perfil consultado, como fazem o
identity e o gateway:

```yaml
spring:
  application:
    name: identity
  profiles:
    active: ${APP_ENV}
  config:
    import:
      - "configserver:${CONFIG_SERVER_URL}"
  cloud:
    config:
      profile: ${spring.profiles.active}
```

Sem `spring.cloud.config.profile`, o Config Data consulta primeiro `/identity/default`, que
devolve só o que é comum, sem banco nem secrets.
O import obrigatório, **sem `optional:`**, faz a inicialização falhar se o servidor estiver
indisponível. O cliente não precisa de nenhuma variável `DEV_` ou `PROD_`.

Nos containers, use `CONFIG_SERVER_URL=http://config-server:8888`, na rede do ambiente.
`localhost`/127.0.0.1 dentro de um container aponta para o próprio container.
Nomes e aliases Docker não definem o perfil Spring.

## Atualizações e limites

As configurações vão dentro da imagem: mudar um YAML exige novo deploy do Config Server.
Mudar um secret exige recriar o container com as novas variáveis. Nos dois casos, os clientes
já iniciados mantêm seus valores: reinicie o microserviço para recarregá-los.
Não há Cloud Bus nem mecanismo próprio de atualização.

**Leitura de configurações não exige autenticação HTTP. Qualquer container das redes
`universum-dev` e `universum-prod` pode consultar configurações e secrets de outras aplicações
e de DEV e PROD.** Essa escolha depende da confiança nos containers dessas redes.
Só leituras (`GET`) são aceitas; os endpoints `/encrypt`, `/decrypt` e `/key` ficam bloqueados.

HTTP simples é uma decisão para este laboratório: o tráfego não sai das redes Docker do host.
Para outras redes, usuários ou requisitos, use HTTPS e autenticação/autorização apropriadas.

Se o servidor estiver indisponível, novos clientes com import obrigatório não iniciam;
clientes já iniciados podem continuar com a configuração que carregaram.
Não há alta disponibilidade.
O health check usa o endpoint oficial e não garante a validade de todas as propriedades dos clientes.

## Testes

```bash
./mvnw clean verify
docker build -t config-server:local .
```

No Windows, use `.\mvnw.cmd clean verify`.

Os testes sobem o Config Server em uma JVM separada, com os YAMLs reais de `configurations/`
e variáveis de ambiente com senhas fictícias. Verificam a troca dos secrets do identity em DEV e PROD,
o checking-account, a preservação dos demais placeholders e tipos, a separação entre ambientes,
os labels, o formato com origem dos valores e a falha da consulta quando falta um secret.
Testes do resolvedor verificam variáveis vazias e senhas com caracteres especiais.
Clientes Spring reais, em outras JVMs sem as variáveis dos secrets, verificam o import
das configurações em DEV e PROD. O log do servidor também é verificado para não conter senhas.
Não é necessário Postgres ou Redis para a suíte.

## Referências oficiais

- [Spring Cloud 2025.1.4 e compatibilidade com Boot 4.1.2](https://spring.io/blog/2026/10/23/spring-cloud-2025-1-4-has-been-released/)
- [Backend de sistema de arquivos (native)](https://docs.spring.io/spring-cloud-config/reference/server/environment-repository/file-system-backend.html)
- [Spring Cloud Config Client](https://docs.spring.io/spring-cloud-config/reference/client.html)
- [Publicação de portas Docker](https://docs.docker.com/get-started/docker-concepts/running-containers/publishing-ports/)
