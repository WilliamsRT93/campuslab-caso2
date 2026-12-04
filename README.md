# CampusLab — Caso 2 · Desarrollo Cloud Native I (DSY1107)

Plataforma de **reserva de laboratorios y equipos académicos**, construida con **microservicios Spring Boot**,
un **BFF** con Spring Security detrás de **AWS API Gateway**, un **frontend React** e identidad con
**Amazon Cognito** (federado a Microsoft Entra ID). Se agregó **mensajería asíncrona con
RabbitMQ** (cluster de 2 nodos, 3 colas con sus colas muertas), base de datos **RDS PostgreSQL** y las rutas del
API Gateway gestionadas con **CloudFormation**. También se agregó **streaming con Apache Kafka**
(Zookeeper de 3 nodos + 3 brokers) para analítica y auditoría de negocio en tiempo real, **sin reemplazar
RabbitMQ**: ambos sistemas de mensajería conviven, cada uno con su propio caso de uso.

> **Para el docente — inicio rápido:** abra el [entorno ya desplegado en AWS](#1-probar-el-entorno-desplegado-en-aws)
> (no requiere instalar nada) o [levante todo en su equipo](#2-levantar-todo-en-local). La
> [validación por consola](#4-validar-que-las-cargas-llegan-a-las-colas) muestra en vivo las cargas a las colas y
> al clúster Kafka.

---

## Arquitectura

```
Navegador (React)                                  Usuario y contraseña ─┐
   │  Login Microsoft (Entra ID) ──► Cognito (JWT) ◄─────────────────────┘
   ▼
AWS API Gateway (HTTP API, 28 rutas explícitas, JWT Authorizer)     <- definido en CloudFormation
   ▼
ms-campuslab-bff (valida JWT + rol + CORS) ──► ms-campuslab-catalogo  (productos)  ──► RDS campuslab_catalogo
                                           └─► ms-campuslab-reservas  (reservas)   ──► RDS campuslab_reservas
                                                      │ publica eventos (RabbitMQ Y Kafka: SOLO produce)
                        ┌─────────────────────────────┴─────────────────────────────┐
                        ▼                                                           ▼
   ┌── Cluster RabbitMQ (2 nodos, EC2 exclusiva, IP elástica) ──┐   ┌── Cluster Kafka (Zookeeper 3 nodos + 3 brokers, EC2 exclusiva) ──┐
   │ cmd.direct (direct) + cmd.topic (topic)                    │   │ campuslab.reservas (3 part., factor 3, delete)                    │
   │   3 colas de negocio ─► TODAS consumidas por               │   │   fuente única de verdad del ciclo de vida de la reserva          │
   │   ms-campuslab-notify (único consumidor RabbitMQ)          │   │   alimenta a la vez reportes Y auditoría                          │
   │ cmd.dead.dlx ─► q.cmd.*.dlq (una por cola)                 │   │ campuslab.audit.timeline (3 part., factor 3, compact)             │
   └─────────────────────────────────────────────────────────────┘   │   SOLO el ultimo estado por reserva; lo produce auditoria         │
ms-campuslab-rabbitmq-admin: topología + API REST/Swagger (:8083)    └────────────────────────────────────────────────────────────────┘
ms-campuslab-notify: email, preparación y voucher (:8086,                        │                         │
  único consumidor, solo consume)                                                ▼                         ▼
                                                                      ms-campuslab-reportes      ms-campuslab-auditoria
                                                                       (:8085, su .dlt propio)    (:8087, su .dlt propio,
                                                                                                    produce audit.timeline)
                                                                   ms-campuslab-kafka-admin: topología + API REST/Swagger (:8084)
                                                                   kafka-ui: panel visual de brokers/tópicos (:8089)
```

**Regla de diseño:** el productor y el consumidor de un mismo flujo **nunca** son el mismo microservicio.
`reservas` es productor puro hacia ambos brokers; `catalogo` es CRUD puro, no mensajea nada; `notify` es el único
consumidor de RabbitMQ; `reportes` y `auditoria` son consumidores Kafka independientes que leen el **mismo**
tópico (`campuslab.reservas`), cada uno con su propio consumer group y su propio `.dlt`; `auditoria` además
produce un segundo tópico propio (`campuslab.audit.timeline`) — un flujo distinto del que consume, así que no
viola la regla.

### Topología de RabbitMQ

| Exchange | Tipo | Routing key / patrón | Cola destino | Cola muerta (DLQ) |
|---|---|---|---|---|
| `cmd.direct` | direct | `email.send` | `q.cmd.email` | `q.cmd.email.dlq` |
| `cmd.direct` | direct | `prep.ticket` | `q.cmd.prep` | `q.cmd.prep.dlq` |
| `cmd.direct` | direct | `voucher.gen` | `q.cmd.voucher` | `q.cmd.voucher.dlq` |
| `cmd.topic` | topic | `email.*` | `q.cmd.email` | `q.cmd.email.dlq` |
| `cmd.topic` | topic | `prep.#` | `q.cmd.prep` | `q.cmd.prep.dlq` |
| `cmd.topic` | topic | `voucher.*` | `q.cmd.voucher` | `q.cmd.voucher.dlq` |
| `cmd.dead.dlx` | direct | nombre de cada cola de negocio | las 3 colas `q.cmd.*.dlq` | — |

Cada cola de negocio recibe por **dos** exchanges a la vez (direct por routing key exacta, topic por patrón) --
así se demuestran ambos tipos de exchange sobre las mismas 3 colas reales, no sobre colas separadas.

- **Productor: `ms-campuslab-reservas`.** Al crear una reserva publica `email.send` (avisar al estudiante) y
  `prep.ticket` (ticket de preparación para el técnico); al cambiar el estado a `APROBADA` o `DEVUELTA` publica
  además `voucher.gen` (comprobante). `ms-campuslab-catalogo` no publica nada — es CRUD puro.
- **Consumidor único: `ms-campuslab-notify`.** Las 3 colas se consumen desde este microservicio (`EmailListener`,
  `PrepListener`, `VoucherListener`) — `reservas` nunca consume sus propias colas (regla de diseño: productor ≠
  consumidor). `@RabbitListener` con **ACK/NACK manual** (`prefetch: 1`) y manejo de errores consolidado
  (`ManejadorErroresListener`): **no recuperable** (mensaje inválido, p. ej. el texto `FORZAR_FALLO` o un payload
  vacío) → NACK sin reencolar y RabbitMQ lo envía a su DLQ; **recuperable** (transitorio, p. ej.
  `FALLO_TRANSITORIO`, `TransientDataAccessException` o un timeout) → se reintenta hasta `max-reintentos` (3)
  republicando el mensaje con la cabecera `x-intentos`, y si se agotan va a la DLQ.
- **Publisher confirms:** el productor usa `publisher-confirm-type: correlated` y `publisher-returns: true`; cada mensaje lleva un
  `CorrelationData` y el log registra `📨 Broker confirmó la recepción (publisher confirm ACK)` (o el NACK / la devolución si el broker no lo acepta).
- **TTL:** las colas de negocio tienen `x-message-ttl` (60 s, parámetro `message-ttl-ms` / `MESSAGE_TTL_MS` del administrador). Un mensaje que espera más
  sin consumidor expira y RabbitMQ lo envía a su DLQ con `reason: expired`. Cambiar el TTL exige borrar y recrear las colas (RabbitMQ no permite redeclararlas con otros argumentos).
- **Centralización:** los nombres viven en `application.yml` y se leen con `@ConfigurationProperties`; solo
  `ms-campuslab-rabbitmq-admin` declara la topología, los demás microservicios únicamente la referencian.

---

## Mensajería Kafka

Streaming de eventos de negocio para **analítica (reportes) y auditoría en tiempo real**, sobre un clúster
**Zookeeper de 3 nodos (quorum) + 3 brokers** (`confluentinc/cp-kafka`) en una EC2 exclusiva, separado de
RabbitMQ: ambos sistemas conviven, cada uno con su caso de uso (RabbitMQ = tareas/colas de trabajo; Kafka =
streaming/analítica).

### Topología de Kafka

| Tópico | Particiones | Factor de replicación | Retención | Cleanup policy | Productor | Consumidores | DLT |
|---|---|---|---|---|---|---|---|
| `campuslab.reservas` | 3 | 3 | 30 días | `delete` | `ms-campuslab-reservas` (`ReservaEventPublisher`) | `ms-campuslab-reportes` y `ms-campuslab-auditoria` | `campuslab.reservas.reportes.dlt` y `campuslab.reservas.auditoria.dlt` (uno por consumidor) |
| `campuslab.audit.timeline` | 3 | 3 | 14 días | `compact` | `ms-campuslab-auditoria` | — (consultado vía `GET /api/kafka/topics`, Kafka-UI) | — |

- **Fuente única de verdad:** `campuslab.reservas` es el tópico de negocio. Cada cambio de estado del
  ciclo de vida de la reserva (`SOLICITADA → APROBADA → EN_PREPARACION → EN_USO → DEVUELTA/CANCELADA`) se publica
  ahí, y **dos** microservicios lo leen a la vez, cada uno con su propio consumer group: `ms-campuslab-reportes`
  genera KPIs de ocupación y `ms-campuslab-auditoria` deja la traza de quién solicitó/aprobó/entregó/devolvió.
- **Segundo tópico (estado actual):** `ms-campuslab-auditoria`, tras persistir cada evento que consume de
  `campuslab.reservas`, republica un resumen en `campuslab.audit.timeline` (key = `reservaId`). Al ser `compact`,
  Kafka conserva solo el **último** mensaje por reserva — un tópico "estado vigente", distinto del historial
  completo. Publicar ahí no viola la regla de diseño: es un flujo diferente del que `auditoria` consume.
- **Config. del cliente:** `bootstrap-servers` apunta a los 3 brokers (`<IP>:9092,<IP>:9093,<IP>:9094`),
  serializers/deserializers JSON (Jackson) tipados por DTO, `AUTO_CREATE_TOPICS_ENABLE=false` a nivel de broker
  (los tópicos y sus `.dlt` se crean explícitamente, nunca de forma implícita) y `KAFKA_ADVERTISED_HOST` fijado a
  la IP elástica (si queda en `localhost`, los productores de la otra EC2 nunca logran publicar: quedan
  reintentando contra `127.0.0.1`).
- **Productor:** `ReservaEventPublisher` (en `ms-campuslab-reservas`) publica **además** de su evento RabbitMQ
  existente, sin tocar esa lógica — sigue siendo productor puro en ambos brokers, nunca consumidor de lo que él
  mismo publica.
- **Consumidores — regla de diseño:** `ms-campuslab-reportes` y `ms-campuslab-auditoria` consumen el **mismo**
  tópico con grupos **distintos** (`reportes-reservas` y `auditoria-reservas`) — ninguno de los dos es quien
  publica, con `@KafkaListener` separado de la lógica de infraestructura (`KafkaConsumerConfig`).
- **Manejo de errores:** `DefaultErrorHandler` + `DeadLetterPublishingRecoverer` por consumidor — un payload
  malformado (JSON inválido o campos faltantes) se enruta a la DLT de **ese** consumidor (nombre fijo, no derivado
  de `record.topic()`, para que los fallos de reportes y de auditoría no se mezclen en la misma DLT) sin bloquear
  los mensajes válidos siguientes; cada `.dlt` se declara como `@Bean NewTopic` (3 particiones, factor 3, igual
  que el tópico de negocio) para que exista antes de que algo intente publicar ahí.
- **Consumer groups y lag:** `reportes-reservas` y `auditoria-reservas`, cada uno balanceado por partición.
  `ms-campuslab-kafka-admin` expone `GET /api/kafka/consumer-groups` (lag total y por partición, offset
  comprometido vs. final) para observar el lag subir con una carga y volver a 0 a medida que se consume.
- **Administrador (`ms-campuslab-kafka-admin`, puerto 8084):** REST + Swagger para crear/listar/eliminar tópicos,
  alterar configuración (retención, `cleanup.policy`) y particiones, e inspeccionar consumer groups — espejo del
  administrador de RabbitMQ. Incluye **casos de prueba prefabricados** (`POST /api/kafka/prueba/publicar`: reserva
  válida o malformada) y **generador de carga** (`POST /api/kafka/prueba/carga`: N mensajes en burst,
  mezcla válido/malformado/mixto) para forzar y observar consumer lag real — un solo mensaje alimenta a la vez
  los dos paneles (reportes y auditoría).
- **Kafka-UI (puerto 8089, `docker-compose` separado):** panel visual de brokers, tópicos, particiones y consumer
  groups — se usan 3 `docker-compose` distintos: clúster RabbitMQ, clúster Kafka y Kafka-UI.

---

## 1. Probar el entorno desplegado en AWS

| Qué | Dónde | Acceso |
|---|---|---|
| **Frontend en AWS** | https://54.152.97.78 (certificado autofirmado: aceptar la advertencia) | botón **"Entrar con usuario y contraseña"** |
| **Swagger** (administrador de RabbitMQ) | http://184.192.138.186:8083/swagger-ui.html | botón **"Obtener token"** (ya trae el usuario Admin) |
| **Panel nativo de RabbitMQ** | http://184.192.138.186:15672 | `admin` / `admin123` |
| **Swagger** (administrador de Kafka) | http://54.198.193.63:8084/swagger-ui/index.html | botón **"Obtener token"** |
| **Panel de reportes** | http://54.198.193.63:8085/api/reportes/reservas | JWT de Cognito |
| **Registro de auditoría** | http://54.198.193.63:8087/api/auditoria | JWT de Cognito |
| **Kafka-UI** (panel de brokers/tópicos) | http://54.198.193.63:8089 | sin autenticación (`AUTH_TYPE: DISABLED`) |
| **API Gateway** | https://df5s3tasua.execute-api.us-east-1.amazonaws.com | JWT de Cognito |

**Usuarios de demostración** (existen en Amazon Cognito, sin segundo factor; solo para este entorno académico):

| Usuario | Contraseña | Correo | Rol en la app |
|---|---|---|---|
| `admin` | `Admin123!` | admin@WRIVAST.onmicrosoft.com | Admin: CRUD completo, cambio de estado y pestaña **"Mensajería (demo DLQ)"** |
| `cliente` | `Cliente123!` | cliente@WRIVAST.onmicrosoft.com | Usuario: consulta y crea reservas |

- La pestaña **Mensajería** (solo Admin) tiene un panel **"Probar exchange, bindings y las 3 colas"**: muestra en vivo (cada 2,5 s) los exchanges, los bindings reales y las colas con sus mensajes, consumidores, publicados, procesados (ACK) y TTL. Permite enviar un mensaje por el exchange con una routing key (el broker lo confirma y el binding lo enruta a su cola), enviar a las 3 colas, marcar `FORZAR_FALLO` para que caiga en la cola muerta o probar una routing key sin binding (el broker la devuelve). Debajo, dos botones envían `FORZAR_FALLO` (uno a la creación, otro a la aprobación) para forzar las 3 DLQ.
- **Swagger:** el botón *Obtener token* hace login contra Cognito, captura el JWT y lo aplica a todas las consultas
  (*Try it out → Execute*); además hay botones de **consulta rápida** del estado de cada cola con un clic. La API del
  administrador valida el JWT y exige el rol Admin (sin token responde 401; con el usuario `cliente`, 403).
- **Exchange topic y validadores:** además del exchange `direct`, `cmd.topic` (topic) enruta por patrón: `email.*` → `q.cmd.email`, `prep.#` → `q.cmd.prep` y `voucher.*` → `q.cmd.voucher`, cada una con su listener, DLX, TTL y cola muerta. El administrador expone validadores visibles en Swagger (etiqueta *Validacion*): `GET /api/rabbitmq/validacion/rutas` (las rutas exigen JWT y las no declaradas devuelven 404, es decir, no hay ruta proxy), `GET /api/rabbitmq/validacion/colas` (listener activo, binding direct Y topic, DLX, TTL y cola muerta) y `POST /api/rabbitmq/validacion/colas/prueba` (publica un mensaje a cada cola y verifica que su listener lo consume sin enviarlo a la DLQ). Desde la consola: `./scripts/validar-mensajeria.sh [rutas|colas|prueba|todo]` y `./scripts/probar-topic.sh`.
- **API del administrador (códigos de respuesta):** valida el cuerpo con Bean Validation (nombres de 3 a 100 caracteres, sin espacios ni símbolos y sin el prefijo
  reservado `amq.`) y responde `{status, error, message, errores}`: **400** validación o nombre reservado, **404** cola o exchange inexistente (al consultar, borrar, purgar o crear
  un binding), **409** al crear una cola o exchange que ya existe. `POST /api/rabbitmq/queues` acepta `conDeadLetter: true` para crear también su cola muerta `<nombre>.dlq`
  enlazada al DLX. Las pruebas unitarias del administrador (`mvn test`) cubren estas reglas.
- El botón "Iniciar sesión con Microsoft" también existe (federación Entra ID → Cognito), pero el tenant de Microsoft
  tiene *Security defaults* y exige verificación en dos pasos; por eso la demostración usa el acceso directo.

### Rutas del API Gateway (CloudFormation, sin proxy)

28 rutas explícitas (negocio, RabbitMQ y Kafka), todas con el autorizador JWT de Cognito (`infra/cloudformation/api-gateway-rutas.yaml`) — ninguna ruta usa `{proxy+}` ni `ANY`, cada recurso/verbo tiene su propia integración:

| Ruta | Quién |
|---|---|
| `GET /api/me` | autenticado |
| `GET`, `POST /api/catalogo/productos` · `GET`, `PUT`, `DELETE /api/catalogo/productos/{id}` | lectura: autenticado · escritura: **Admin** |
| `GET`, `POST /api/reservas` · `GET`, `PUT`, `DELETE /api/reservas/{id}` | autenticado |
| `PUT /api/reservas/{id}/status` | **Admin** u **Operador** |
| `GET /api/rabbitmq/topologia` · `POST /api/rabbitmq/publicar` | **Admin** (van al administrador de RabbitMQ, puerto 8083) |
| `GET/POST /api/kafka/topics` · `GET/DELETE /api/kafka/topics/{nombre}` · `PATCH .../config` · `PATCH .../particiones` | **Admin** (van al administrador de Kafka, puerto 8084) |
| `GET /api/kafka/consumer-groups` · `GET /api/kafka/consumer-groups/{groupId}` | **Admin** (lag y balanceo por partición) |
| `POST /api/kafka/prueba/publicar` · `POST /api/kafka/prueba/carga` | **Admin** (casos prefabricados y generador de carga/lag) |
| `GET /api/reportes/reservas` | **Admin** (va a `ms-campuslab-reportes`, puerto 8085) |
| `GET /api/auditoria` | **Admin** (va a `ms-campuslab-auditoria`, puerto 8087 — microservicio distinto de reportes, aunque lee el mismo tópico) |

Códigos: **200/201/204** correcto · **400** esquema inválido (`nombre`, `rut` con formato `12345678-9` y dígito verificador válido (módulo 11), `fecha` ISO) ·
**401** sin token o inválido · **403** rol sin permiso.

---

## 2. Levantar todo en local

**Requisitos:** Java 17, Maven 3.9+, Node 20+, Docker con Compose, y Git Bash (Windows) o una terminal bash.

```bash
git clone https://github.com/WilliamsRT93/campuslab-caso2.git && cd campuslab-caso2

# 1) RabbitMQ: cluster de 2 nodos (panel en http://localhost:15672, admin / admin123)
cd infra/rabbitmq/cluster && docker compose up -d && cd ../../..

# 1b) Kafka: Zookeeper (3 nodos) + 3 brokers, y Kafka-UI (panel en http://localhost:8089)
cd infra/kafka/cluster   && docker compose up -d && cd ../../..
cd infra/kafka/kafka-ui  && docker compose up -d && cd ../../..

# 2) Compilar los microservicios con Maven
./scripts/compilar-todo.sh                 # o, de a uno:  cd ms-campuslab-catalogo && mvn spring-boot:run

# 3) Levantar los microservicios (una terminal cada uno; por defecto usan H2 en memoria, RabbitMQ y Kafka en localhost)
#    El administrador de RabbitMQ va PRIMERO: declara las colas, exchanges y bindings que necesita notify.
cd ms-campuslab-rabbitmq-admin   && SECURITY_ENABLED=false mvn spring-boot:run                # :8083
cd ms-campuslab-kafka-admin      && SECURITY_ENABLED=false mvn spring-boot:run                # :8084 (crear los 2 topicos antes de publicar)
cd ms-campuslab-notify           && mvn spring-boot:run                                       # :8086 (único consumidor RabbitMQ)
cd ms-campuslab-reportes         && SECURITY_ENABLED=false mvn spring-boot:run                # :8085 (consume campuslab.reservas)
cd ms-campuslab-auditoria        && SECURITY_ENABLED=false mvn spring-boot:run                # :8087 (consume el MISMO campuslab.reservas, otro grupo; produce audit.timeline)
cd ms-campuslab-catalogo         && mvn spring-boot:run                                       # :8081 (CRUD puro, sin mensajeria)
cd ms-campuslab-reservas         && mvn spring-boot:run                                       # :8082
cd ms-campuslab-bff              && mvn spring-boot:run -Dspring-boot.run.profiles=local      # :8080 (sin validar JWT)

# 4) Frontend (usa los identificadores públicos del entorno demo; el login requiere internet)
cd frontend-campuslab && cp .env.example .env && npm install && npm run dev                 # http://localhost:5173
```

- Swagger local: http://localhost:8083/swagger-ui.html (con `SECURITY_ENABLED=false` no pide token).
- Para usar **PostgreSQL** en vez de H2 se definen `DB_URL`, `DB_DRIVER`, `DB_USER` y `DB_PASSWORD`; para otro broker,
  `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASS` (ver `infra/apps/.env.example`).
- El frontend local contra el entorno demo funciona porque el CORS y los *callback URLs* de Cognito incluyen
  `http://localhost:5173`.

---

## 3. Infraestructura en AWS

| Recurso | Detalle |
|---|---|
| **EC2 `campuslab-ec2`** (IP elástica `54.152.97.78`) | BFF `:8080`, catalogo, reservas, notify y frontend (nginx con HTTPS) en Docker |
| **EC2 `campuslab-rabbitmq`** (IP elástica `184.192.138.186`) | Cluster RabbitMQ en Docker (`restart: unless-stopped`) y el administrador (`systemd`, `:8083`) |
| **EC2 `campuslab-kafka`** (IP elástica `54.198.193.63`) | Cluster Kafka (Zookeeper 3 nodos + 3 brokers), Kafka-UI (`:8089`), kafka-admin (`:8084`), reportes (`:8085`) y auditoría (`:8087`) en Docker |
| **RDS PostgreSQL** | bases `campuslab_reservas` y `campuslab_catalogo` (visualizables con DBeaver) |
| **API Gateway + Cognito** | HTTP API con JWT Authorizer; User Pool federado con Microsoft Entra ID |
| **CloudFormation** | stacks `campuslab-ec2-infraestructura` (EC2 + IP elástica, `DeletionPolicy: Retain`) y `campuslab-api-gateway` (rutas, integraciones, autorizador y CORS) |

Las EC2 se conectan entre sí por **SSH** con IP privada.

```bash
# Crear / actualizar las 3 EC2 + 3 IP elástica (una sola vez; no las recrea en despliegues posteriores)
aws cloudformation deploy --stack-name campuslab-ec2-infraestructura \
  --template-file infra/cloudformation/ec2-infraestructura.yaml \
  --parameter-overrides ImageId=<ami-al2023> SubnetId=<subnet> \
    AppsSecurityGroupId=<sg-apps> RabbitMqSecurityGroupId=<sg-rabbitmq> KafkaSecurityGroupId=<sg-kafka> \
    AppsKeyName=<key-apps> RabbitMqKafkaKeyName=<key-rabbitmq-kafka>

# Crear / actualizar las rutas del API Gateway (cambia las *BaseUrl si cambia alguna IP elástica)
aws cloudformation deploy --stack-name campuslab-api-gateway \
  --template-file infra/cloudformation/api-gateway-rutas.yaml \
  --parameter-overrides BackendBaseUrl=http://<IP-ELASTICA-EC2-APPS>:8080 FrontendOriginNube=https://<IP-ELASTICA-EC2-APPS> \
    RabbitAdminBaseUrl=http://<IP-ELASTICA-EC2-RABBITMQ>:8083 \
    KafkaAdminBaseUrl=http://<IP-ELASTICA-EC2-KAFKA>:8084 \
    ReportesBaseUrl=http://<IP-ELASTICA-EC2-KAFKA>:8085 \
    AuditoriaBaseUrl=http://<IP-ELASTICA-EC2-KAFKA>:8087
```

Otros archivos de despliegue: `infra/apps/compose.yml` (microservicios + frontend), `infra/rabbitmq/cluster/`
(`docker-compose.yml`, `rabbitmq.conf`) y `infra/rabbitmq/admin/` (`rabbitmq-admin.service`), `infra/kafka/cluster/`
(Zookeeper 3 nodos + 3 brokers), `infra/kafka/apps/` (kafka-admin, reportes, auditoría — `network_mode: host` hacia
el clúster), `infra/kafka/kafka-ui/`, `infra/cognito/` y `infra/apigateway/`.

---

## 4. Validar que las cargas llegan a las colas

Los scripts usan **solo bash y curl** (incluidos en Git Bash de Windows). Se ejecutan desde
la raíz del repositorio con **dos terminales**:

```bash
# Terminal 1 — listener de colas en vivo (cargas que entran, ACK de los workers y mensajes en las DLQ)
./ms-campuslab-rabbitmq-admin/monitor-colas.sh                      # por defecto apunta a AWS
./ms-campuslab-rabbitmq-admin/monitor-colas.sh localhost admin admin123   # contra RabbitMQ local

# Terminal 2 — CRUD completo por consola contra el API Gateway (login Cognito + 18 verificaciones)
./scripts/crud-consola.sh --dlq          # --dlq además fuerza un mensaje a cada cola muerta

# Prueba del exchange topic (email.* / prep.# / voucher.*)
./scripts/probar-topic.sh

# Validación de rutas (sin proxy), colas RabbitMQ (listener/binding/DLX/TTL/DLQ) y prueba de consumo real
./scripts/validar-mensajeria.sh todo
```

**Kafka:** desde Swagger del administrador (`:8084`) o por el API Gateway, con un token de Admin:

```bash
# Crear el tópico de negocio (particiones, factor de replicación, retención y cleanup policy)
curl -X POST "$API/api/kafka/topics" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"nombre":"campuslab.reservas","particiones":3,"factorReplicacion":3,"retencionMs":2592000000,"cleanupPolicy":"delete"}'

# Crear el segundo topico (compactado, "estado actual" de auditoria)
curl -X POST "$API/api/kafka/topics" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"nombre":"campuslab.audit.timeline","particiones":3,"factorReplicacion":3,"retencionMs":1209600000,"cleanupPolicy":"compact"}'

# Caso prefabricado: reserva válida -> debe aparecer en GET /api/reportes/reservas Y en GET /api/auditoria a la vez
curl -X POST "$API/api/kafka/prueba/publicar" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"tipoCaso":"VALIDO"}'

# Generar carga para forzar y observar consumer lag (sube y luego vuelve a 0 a medida que se consume)
curl -X POST "$API/api/kafka/prueba/carga" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"cantidadMensajes":300,"tipoCaso":"MIXTO"}'
curl "$API/api/kafka/consumer-groups" -H "Authorization: Bearer $TOKEN"   # lagTotal por grupo y por partición
```

| Script | Para qué sirve |
|---|---|
| `ms-campuslab-rabbitmq-admin/monitor-colas.sh` | Muestra con colores e iconos cada **📥 carga**, cada **✅ ACK** y cada **💀 mensaje en cola muerta** (con su contenido) |
| `scripts/crud-consola.sh` | Login en Cognito y prueba de todas las rutas: CRUD de catálogo y reservas, 401, 403 y 400 |
| `scripts/probar-topic.sh` | Publica en el exchange topic con distintas routing keys y muestra a qué cola(s) enruta el broker |
| `scripts/validar-mensajeria.sh [rutas\|colas\|prueba\|todo]` | Valida que el API Gateway no tiene rutas proxy, y que cada cola RabbitMQ tiene listener, binding, DLX, TTL y DLQ (con prueba real de consumo) |
| `scripts/listener-ssh.sh colas\|logs\|estado` | Lo mismo **por SSH** en las EC2: monitor dentro del servidor, logs en vivo de los microservicios (productor, consumidor, ACK y DLQ) y foto del estado (requiere las claves `.pem` del equipo) |
| `scripts/compilar-todo.sh` | `mvn clean package` de los microservicios |

Colección Postman en `postman/` y guías en `docs/`.

---

## Estructura del repositorio

```
campuslab-caso2/
├── frontend-campuslab/            React + Vite + TypeScript (login Microsoft o usuario/contraseña, PKCE con Cognito)
├── ms-campuslab-bff/              BFF Spring Boot + Spring Security (valida JWT, roles y CORS)
├── ms-campuslab-catalogo/         Catálogo (CRUD, JPA); CRUD puro, sin mensajería
├── ms-campuslab-reservas/         Reservas (CRUD, validación); SOLO publica (RabbitMQ y Kafka)
├── ms-campuslab-notify/           Único consumidor RabbitMQ: email, preparación y voucher
├── ms-campuslab-rabbitmq-admin/   Topología RabbitMQ (REST + Swagger con JWT) y monitor-colas.sh
├── ms-campuslab-kafka-admin/      Administrador de Kafka (REST + Swagger): tópicos, config, consumer groups, pruebas/carga
├── ms-campuslab-reportes/         Consumidor Kafka de `campuslab.reservas` (panel de ocupación en tiempo real)
├── ms-campuslab-auditoria/        Consumidor del MISMO `campuslab.reservas` + productor de `campuslab.audit.timeline`
├── scripts/                       crud-consola.sh, probar-topic.sh, validar-mensajeria.sh, listener-ssh.sh, compilar-todo.sh
├── infra/
│   ├── cloudformation/            EC2 + IP elástica, y rutas del API Gateway (CloudFormation)
│   ├── rabbitmq/
│   │   ├── cluster/               Cluster de 2 nodos (docker compose) y rabbitmq.conf
│   │   └── admin/                 Servicio systemd del administrador de RabbitMQ
│   ├── kafka/
│   │   ├── cluster/               Zookeeper (3 nodos) + 3 brokers Kafka (docker compose)
│   │   ├── apps/                  kafka-admin, reportes y auditoría (docker compose)
│   │   └── kafka-ui/              Panel visual de Kafka (docker compose separado)
│   ├── apps/                      docker-compose de los microservicios y el frontend para la EC2
│   ├── cognito/  apigateway/      Scripts de Cognito/Entra y del API Gateway (versión inicial)
├── postman/                       Colección de pruebas (200 / 400 / 401 / 403)
└── docs/                          Arquitectura, despliegue y demostración
```

## Tecnologías

Java 17 · Spring Boot 3.5 (Web, Data JPA, AMQP, Kafka, Security OAuth2 Resource Server, Validation, Actuator) ·
springdoc-openapi (Swagger) · RabbitMQ 3.12 (cluster) · Apache Kafka 7.6 + Zookeeper (cluster de 3 nodos) ·
Kafka-UI · PostgreSQL (RDS) / H2 · React + Vite + TypeScript · Amazon Cognito · Microsoft Entra ID ·
AWS API Gateway · CloudFormation · EC2 · Docker Compose · nginx.

## Notas

- El tráfico API Gateway → BFF/administradores viaja por HTTP (sin TLS); el frontend sí se sirve por HTTPS con un
  certificado autofirmado.
- Las credenciales de la tabla son de **demostración** de este entorno académico (AWS Academy); no se reutilizan en
  otros sistemas. Las claves de AWS, la contraseña de la base de datos y las claves SSH **no** se versionan.
- Las IP elásticas se mantienen mientras el laboratorio de AWS Academy esté activo; los stacks de CloudFormation
  tienen `DeletionPolicy: Retain` en las EC2 y las IP elásticas, así que borrar o reemplazar el stack nunca
  interrumpe el servicio ni cambia las IP.
- RabbitMQ y Kafka conviven: RabbitMQ para tareas/colas de trabajo (email, preparación, voucher), Kafka para
  streaming/analítica (reportes, auditoría) — ninguno reemplaza al otro.
