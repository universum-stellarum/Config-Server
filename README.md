# Aldebaran

> **Aldebaran** é uma gigante laranja que fica a cerca de 65 anos-luz da Terra. Seu nome vem
> do árabe *al-Dabarān*, "o seguidor": ela parece seguir o aglomerado das Plêiades pelo céu.
> Apesar disso, não faz parte do aglomerado das Híades, com o qual costuma ser confundida,
> e é uma das estrelas mais brilhantes da constelação de Touro.

Um Spring Cloud Config Server para estudos: **uma instância**, com as configurações dos
microserviços nos perfis `dev` e `prod` guardadas no próprio projeto. Os secrets sensíveis vêm
de variáveis de ambiente do servidor. A API é publicada somente no IP privado da Tailscale do
servidor Linux.

Java 21 · Spring Boot 4.1.2 · Spring Cloud 2025.1.4 (Config 5.0.6) · Maven · Docker Compose.
As versões são gerenciadas pelo parent do Boot e pelo BOM do Cloud, mantendo a verificação de compatibilidade.

## Como funciona

```text
IntelliJ / microserviços Docker
             │
             │ HTTP pela rede privada — /identity/dev ou /identity/prod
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
├── config/SecurityConfiguration.java
├── logging/RequestLogFilter.java
└── secrets/EnvironmentSecretResolver.java   # troca ${DEV_*} e ${PROD_*} pelas variáveis de ambiente
src/main/resources/application.yml
src/main/resources/configurations/           # configurações dos microserviços
src/test/java/                               # integração real com HTTP e Config Client
Dockerfile
compose.yml
docker/healthcheck.sh
.env.example
docs/VERIFICACAO.md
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
mesmo nome. O cliente recebe o valor pronto e não precisa de nenhuma dessas variáveis. Isso é
feito por `EnvironmentSecretResolver`, no ponto de extensão oficial `EnvironmentEncryptor`, o
mesmo que o Spring usa para valores `{cipher}`.

- Só nomes que começam com `DEV_` ou `PROD_` são resolvidos no servidor. Qualquer outro
  placeholder, como `${gateway.routes.identity}` ou `${HOME}`, segue intacto para o cliente
  resolver; assim um placeholder no YAML nunca expõe outras variáveis do container.
- Se a variável não existir ou estiver vazia, a consulta daquele serviço falha com 500 e o log
  do servidor diz qual variável falta, sem mostrar valores. O cliente não sobe com senha vazia.
- Cada resposta usa só as variáveis do próprio ambiente: `/identity/dev` não depende das
  variáveis `PROD_`, e vice-versa.

Secrets atuais, no formato `<AMBIENTE>_<SERVIÇO>_<CAMPO>`:

| Variável | Usada em |
| --- | --- |
| `DEV_IDENTITY_USERNAME`, `DEV_IDENTITY_PASSWORD` | `identity-dev.yaml`, Postgres de dev |
| `DEV_IDENTITY_REDIS_USERNAME`, `DEV_IDENTITY_REDIS_PASSWORD` | `identity-dev.yaml`, Redis de dev |
| `PROD_IDENTITY_USERNAME`, `PROD_IDENTITY_PASSWORD` | `identity-prod.yaml`, Postgres de prod |
| `PROD_IDENTITY_REDIS_USERNAME`, `PROD_IDENTITY_REDIS_PASSWORD` | `identity-prod.yaml`, Redis de prod |

Para um secret novo, use `${DEV_<SERVIÇO>_<CAMPO>}` no `<serviço>-dev.yaml` e
`${PROD_<SERVIÇO>_<CAMPO>}` no `<serviço>-prod.yaml`, e adicione as variáveis ao `compose.yml`,
ao `.env.example`, a esta tabela e ao Environment do Dokploy.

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

O isolamento de verdade vem do Redis: um usuário por serviço e ambiente, com ACL restrito ao
prefixo. Mesmo com um bug, o Redis recusa o acesso às chaves de outro serviço ou ambiente:

```text
ACL SETUSER identity-dev on >SENHA ~identity:dev:* &identity:dev:* +@all -@dangerous
ACL SETUSER identity-prod on >SENHA ~identity:prod:* &identity:prod:* +@all -@dangerous
```

Use esses usuários e senhas em `DEV_IDENTITY_REDIS_*` e `PROD_IDENTITY_REDIS_*`.

## 2. Configure as variáveis do Aldebaran

Copie `.env.example` para `.env` local ou preencha Environment no Dokploy.

| Variável | Uso |
| --- | --- |
| `CONFIG_SERVER_BIND_IP` | IPv4 da Tailscale realmente atribuído ao host Linux; obrigatório no Compose |
| `DEV_*`, `PROD_*` | Secrets dos serviços; veja a tabela acima |

A porta é fixa: `8888`.
Nunca versione o `.env`.
Valores com caracteres especiais devem usar aspas simples no formato dotenv.
O Compose usa `environment:` para encaminhar explicitamente cada variável; um arquivo
`.env` ao lado do Compose, sozinho, não injeta tudo no processo.

## 3. Implante uma instância no Dokploy

O host deve ter Docker e Tailscale em funcionamento, com a interface de rede do host.
Este Compose pressupõe Tailscale no Linux, não um endereço disponível somente dentro
de um container/sidecar ou em modo userspace.

Antes do deploy, no host:

```bash
tailscale status
tailscale ip -4
ip -4 addr show dev tailscale0
```

Use em `CONFIG_SERVER_BIND_IP` o endereço presente nessa interface.
`100.64.10.1` é apenas ilustrativo: não está fixado na aplicação.
Não use `0.0.0.0`, um IP público ou o endereço Tailscale do seu computador.

No Dokploy:

1. Crie **um** recurso Docker Compose para o repositório `universum-stellarum/Config-Server`.
2. Selecione `compose.yml` no modo Docker Compose, não Docker Stack/Swarm.
3. Preencha Environment com as variáveis acima.
4. Faça deploy com build. Não configure domínio público, proxy público ou Cloudflare Tunnel.

Para reproduzir no host Linux:

```bash
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

Para construir apenas a imagem: `docker build -t config-server:local .`.

O mapeamento de porta usa `host_ip: ${CONFIG_SERVER_BIND_IP}`, sem fallback para todas as interfaces.
Se o IP não existir no host, corrija a interface antes de continuar; não troque por `0.0.0.0`.
Mantenha o serviço Tailscale ativo antes de iniciar o container, inclusive após reiniciar o host.

A imagem final usa JRE 21 e UID/GID 10001. O Compose mantém restart policy, health check,
filesystem somente leitura, capabilities removidas e ausência de privilégios.
Não é necessário compartilhar a rede Docker dos microserviços: eles usarão o IP privado do host.

## 4. Teste a rede privada

No host, confirme a publicação específica sem imprimir as variáveis secretas:

```bash
docker inspect "$(docker compose ps -q config-server)" --format '{{json .HostConfig.PortBindings}}'
curl --fail http://SEU_IP_TAILSCALE:8888/actuator/health
curl --fail http://SEU_IP_TAILSCALE:8888/gateway/dev
```

Repita o curl no computador conectado à Tailscale antes de iniciar o cliente no IntelliJ.
No PowerShell, use `curl.exe`. Lembre que `/identity/dev` devolve as senhas em texto claro:
consulte em terminal privado.

Teste também **a partir da rede do container cliente**, pois Docker → IP Tailscale do host
depende de roteamento e regras de firewall/NAT:

```bash
docker run --rm --network NOME_DA_REDE_DO_CLIENTE curlimages/curl:latest \
  --fail --connect-timeout 5 http://SEU_IP_TAILSCALE:8888/actuator/health
```

Se não conectar, confira `tailscale status`, `ip route`, regras de acesso da tailnet,
regras do firewall e o encaminhamento/NAT do Docker. Não desabilite indiscriminadamente o firewall.
Verifique tanto host→serviço quanto container→host; sucesso no host não garante sucesso no container.

Restrinja a porta 8888 às origens necessárias nas regras de rede e da tailnet.
A publicação por IP não substitui a análise das regras do Docker/firewall nem impede acesso
de outros containers/usuários confiáveis do host. Não conecte o serviço a um proxy público.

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

Use o mesmo endereço na execução local pelo IntelliJ e nos containers.
`localhost`/127.0.0.1 dentro de um container aponta para o próprio container.
Nomes e aliases Docker não definem o perfil Spring.

## Atualizações e limites

As configurações vão dentro da imagem: mudar um YAML exige novo deploy do Config Server.
Mudar um secret exige recriar o container com o novo Environment. Nos dois casos, os clientes
já iniciados mantêm seus valores: reinicie o microserviço para recarregá-los.
Não há Cloud Bus nem mecanismo próprio de atualização.

**Leitura de configurações não exige autenticação HTTP. Qualquer cliente que consiga acessar
a API privada pode consultar configurações e secrets de outras aplicações e de DEV e PROD.**
Essa escolha depende da confiança nos dispositivos/usuários da VPN e nas regras do host.
Só leituras (`GET`) são aceitas; os endpoints `/encrypt`, `/decrypt` e `/key` ficam bloqueados.

HTTP simples é uma decisão para este laboratório, no trajeto privado protegido pela Tailscale.
O trecho local Docker→host depende da segurança do próprio host/rede Docker.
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

Os testes sobem o Config Server com os YAMLs reais de `configurations/` e senhas fictícias nas
variáveis `DEV_*` e `PROD_*`. Verificam os dois perfis do identity e do gateway, a troca dos secrets,
a preservação dos demais placeholders, a separação entre DEV e PROD, o bloqueio de escrita e
criptografia, a ausência de secrets no log e clientes Spring reais em JVMs separadas, que recebem
usuários e senhas sem ter nenhuma variável `DEV_` ou `PROD_`.
Não é necessário Tailscale, Postgres ou Redis para a suíte.

Resultados realmente executados e limitações do ambiente: [docs/VERIFICACAO.md](docs/VERIFICACAO.md).

## Referências oficiais

- [Spring Cloud 2025.1.4 e compatibilidade com Boot 4.1.2](https://spring.io/blog/2026/10/23/spring-cloud-2025-1-4-has-been-released/)
- [Backend de sistema de arquivos (native)](https://docs.spring.io/spring-cloud-config/reference/server/environment-repository/file-system-backend.html)
- [Spring Cloud Config Client](https://docs.spring.io/spring-cloud-config/reference/client.html)
- [Publicação de portas Docker](https://docs.docker.com/get-started/docker-concepts/running-containers/publishing-ports/)
