# CampusLab — Caso 2 · Desarrollo Cloud Native I (DSY1107) · EP3 + EP5

Plataforma de **reserva de laboratorios y equipos académicos**, construida con **microservicios Spring Boot**,
un **BFF** con Spring Security detrás de **AWS API Gateway**, un **frontend React** e identidad con
**Amazon Cognito** (federado a Microsoft Entra ID). En la **EP3** se agregó **mensajería asíncrona con
RabbitMQ** (cluster de 2 nodos, 5 colas con sus colas muertas), base de datos **RDS PostgreSQL** y las rutas del
API Gateway gestionadas con **CloudFormation**. En la **EP5** se agregó **streaming con Apache Kafka**
(Zookeeper + 2 brokers) para analítica y auditoría de negocio en tiempo real, **sin reemplazar RabbitMQ**: ambos
sistemas de mensajería conviven, cada uno con su propio caso de uso.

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
ms-campuslab-bff (valida JWT + rol + CORS) ──► ms-campuslab-catalog  (productos)  ──► RDS campuslab_catalog
                                           └─► ms-campuslab-bookings (reservas)   ──► RDS campuslab_bookings
                                                      │ publican eventos (RabbitMQ Y Kafka: SOLO producen)
                        ┌─────────────────────────────┴─────────────────────────────┐
                        ▼                                                           ▼
   ┌── Cluster RabbitMQ (2 nodos, EC2 exclusiva, IP elástica) ──┐   ┌── Cluster Kafka (Zookeeper + 2 brokers, EC2 exclusiva) ──┐
   │ campuslab.exchange (direct) + campuslab.eventos (topic)    │   │ campuslab.ventas (3 part., factor 2)                     │
   │   5 colas de negocio ─► TODAS consumidas por               │   │ campuslab.auditoria (3 part., factor 2)                 │
   │   ms-campuslab-notify (único consumidor RabbitMQ)          │   │   ambos con su propio <topico>.dlt                       │
   │ campuslab.dlx ─► cola-*-dlq (una por cola)                 │   └───────────────────────────────────────────────────────┘
   └─────────────────────────────────────────────────────────────┘             │                         │
ms-campuslab-rabbitmq-admin: topología + API REST/Swagger (:8083)              ▼                         ▼
ms-campuslab-notify: notificaciones, documentos, auditoría,       ms-campuslab-reporteria      ms-campuslab-auditoria
  eventos-reservas y eventos-catalogo (:8086, solo consume)        (consume ventas, :8085)       (consume auditoría, :8087)
                                                                   ms-campuslab-kafka-admin: topología + API REST/Swagger (:8084)
                                                                   kafka-ui: panel visual de brokers/tópicos (:8089)
```

**Regla de diseño (EP5):** el productor y el consumidor de un mismo flujo **nunca** son el mismo microservicio.
`bookings` y `catalog` son productores puros hacia ambos brokers; `notify` es el único consumidor de RabbitMQ;
`reporteria` y `auditoria` son consumidores Kafka independientes, cada uno con su propio tópico, su propio
`.dlt` y su propio consumer group — ninguno publica lo que consume.

### Topología de RabbitMQ

| Exchange | Tipo | Routing key / patrón | Cola destino | Cola muerta (DLQ) |
|---|---|---|---|---|
| `campuslab.exchange` | direct | `reserva.notificacion` | `cola-notificaciones` | `cola-notificaciones-dlq` |
| `campuslab.exchange` | direct | `reserva.documento` | `cola-documentos` | `cola-documentos-dlq` |
| `campuslab.exchange` | direct | `reserva.auditoria` | `cola-auditoria` | `cola-auditoria-dlq` |
| `campuslab.eventos` | topic | `reserva.#` | `cola-eventos-reservas` | `cola-eventos-reservas-dlq` |
| `campuslab.eventos` | topic | `catalogo.#` | `cola-eventos-catalogo` | `cola-eventos-catalogo-dlq` |
| `campuslab.dlx` | direct | routing key de cada cola de negocio | las 5 colas `*-dlq` | — |

- **Productores:** `bookings` y `catalog` publican (crear una reserva publica 2 eventos; crear/editar/eliminar un
  producto publica 1 evento de auditoría y eventos al exchange topic).
- **Consumidor único: `ms-campuslab-notify`.** Las 5 colas se consumen desde este microservicio (`NotificacionListener`,
  `DocumentoListener`, `AuditoriaListener`, `EventosReservasListener`, `EventosCatalogoListener`) — ni `bookings` ni
  `catalog` consumen sus propias colas (regla de diseño EP3/EP5: productor ≠ consumidor).
  `@RabbitListener` con **ACK/NACK manual** (`prefetch: 1`) y manejo de errores consolidado (`ManejadorErroresListener`):
  **no recuperable** (mensaje inválido, p. ej. el texto `FORZAR_FALLO` o un payload vacío) → NACK sin reencolar y RabbitMQ lo envía a su DLQ;
  **recuperable** (transitorio, p. ej. `FALLO_TRANSITORIO`, `TransientDataAccessException` o un timeout) → se reintenta hasta `max-reintentos` (3) republicando
  el mensaje con la cabecera `x-intentos`, y si se agotan va a la DLQ.
- **Publisher confirms:** los productores usan `publisher-confirm-type: correlated` y `publisher-returns: true`; cada mensaje lleva un
  `CorrelationData` y el log registra `📨 Broker confirmó la recepción (publisher confirm ACK)` (o el NACK / la devolución si el broker no lo acepta).
- **TTL:** las colas de negocio tienen `x-message-ttl` (60 s, parámetro `message-ttl-ms` / `MESSAGE_TTL_MS` del administrador). Un mensaje que espera más
  sin consumidor expira y RabbitMQ lo envía a su DLQ con `reason: expired`. Cambiar el TTL exige borrar y recrear las colas (RabbitMQ no permite redeclararlas con otros argumentos).
- **Centralización:** los nombres viven en `application.yml` y se leen con `@ConfigurationProperties`; solo
  `ms-campuslab-rabbitmq-admin` declara la topología, los demás microservicios únicamente la referencian.

---

## Mensajería Kafka (EP5)

Streaming de eventos de negocio para **analítica (ventas) y auditoría en tiempo real**, sobre un clúster
**Zookeeper + 2 brokers** (`confluentinc/cp-kafka`) en una EC2 exclusiva, separado de RabbitMQ: ambos sistemas
conviven, cada uno con su caso de uso (RabbitMQ = tareas/colas de trabajo; Kafka = streaming/analítica).

### Topología de Kafka

| Tópico | Particiones | Factor de replicación | Retención | Cleanup policy | Productor | Consumidor | DLT |
|---|---|---|---|---|---|---|---|
| `campuslab.ventas` | 3 | 2 | 168 h (`KAFKA_LOG_RETENTION_HOURS`) | `delete` | `ms-campuslab-bookings` (`ReservaEventPublisher`) | `ms-campuslab-reporteria` | `campuslab.ventas.dlt` |
| `campuslab.auditoria` | 3 | 2 | 168 h | `delete` | `ms-campuslab-catalog` (`AuditoriaEventPublisher`) | `ms-campuslab-auditoria` | `campuslab.auditoria.dlt` |

- **Config. del cliente:** `bootstrap-servers` apunta a los 2 brokers (`<IP>:9092,<IP>:9093`), serializers/deserializers
  JSON (Jackson) tipados por DTO, `AUTO_CREATE_TOPICS_ENABLE=false` a nivel de broker (los tópicos y sus `.dlt` se
  crean explícitamente, nunca de forma implícita) y `KAFKA_ADVERTISED_HOST` fijado a la IP elástica (si queda en
  `localhost`, los productores de la otra EC2 nunca logran publicar: quedan reintentando contra `127.0.0.1`).
- **Productores:** `ReservaEventPublisher` (bookings) y `AuditoriaEventPublisher` (catalog) publican **además** de
  su evento RabbitMQ existente, sin tocar esa lógica — cada microservicio sigue siendo productor puro en ambos
  brokers, nunca consumidor de lo que él mismo publica.
- **Consumidores — regla de diseño:** `ms-campuslab-reporteria` consume **solo** `campuslab.ventas` (panel de
  ventas en tiempo real) y `ms-campuslab-auditoria` consume **solo** `campuslab.auditoria` (registro de auditoría:
  quién creó/editó/eliminó qué) — microservicios **distintos** entre sí y distintos de quien publica, con
  `@KafkaListener` separado de la lógica de infraestructura (`KafkaConsumerConfig`).
- **Manejo de errores:** `DefaultErrorHandler` + `DeadLetterPublishingRecoverer` — un payload malformado (JSON
  inválido o campos faltantes) se enruta a `<tópico>.dlt` sin bloquear los mensajes válidos siguientes; los
  `.dlt` se declaran como `@Bean NewTopic` en cada consumidor (3 particiones, factor 2, igual que el tópico de
  negocio) para que existan antes de que algo intente publicar en ellos.
- **Consumer groups y lag:** `reporteria-ventas` y `reporteria-auditoria`, cada uno balanceado por partición.
  `ms-campuslab-kafka-admin` expone `GET /api/kafka/consumer-groups` (lag total y por partición, offset
  comprometido vs. final) para observar el lag subir con una carga y volver a 0 a medida que se consume.
- **Administrador (`ms-campuslab-kafka-admin`, puerto 8084):** REST + Swagger para crear/listar/eliminar tópicos,
  alterar configuración (retención, `cleanup.policy`) y particiones, e inspeccionar consumer groups — espejo del
  administrador de RabbitMQ. Incluye **casos de prueba prefabricados** (`POST /api/kafka/prueba/publicar`: venta o
  auditoría, válido o malformado) y **generador de carga** (`POST /api/kafka/prueba/carga`: N mensajes en burst,
  mezcla válido/malformado/mixto) para forzar y observar consumer lag real.
- **Kafka-UI (puerto 8089, `docker-compose` separado):** panel visual de brokers, tópicos, particiones y consumer
  groups — rúbrica EP5 exige 3 `docker-compose` distintos: clúster RabbitMQ, clúster Kafka y Kafka-UI.

---

## 1. Probar el entorno desplegado en AWS

| Qué | Dónde | Acceso |
|---|---|---|
| **Frontend en AWS** | https://54.152.97.78 (certificado autofirmado: aceptar la advertencia) | botón **"Entrar con usuario y contraseña"** |
| **Swagger** (administrador de RabbitMQ) | http://184.192.138.186:8083/swagger-ui.html | botón **"Obtener token"** (ya trae el usuario Admin) |
| **Panel nativo de RabbitMQ** | http://184.192.138.186:15672 | `admin` / `admin123` |
| **Swagger** (administrador de Kafka, EP5) | http://54.198.193.63:8084/swagger-ui/index.html | botón **"Obtener token"** |
| **Panel de ventas** (reportería, EP5) | http://54.198.193.63:8085/api/reporteria/ventas | JWT de Cognito |
| **Registro de auditoría** (EP5) | http://54.198.193.63:8087/api/reporteria/auditoria | JWT de Cognito |
| **Kafka-UI** (panel de brokers/tópicos, EP5) | http://54.198.193.63:8089 | sin autenticación (`AUTH_TYPE: DISABLED`) |
| **API Gateway** | https://df5s3tasua.execute-api.us-east-1.amazonaws.com | JWT de Cognito |

**Usuarios de demostración** (existen en Amazon Cognito, sin segundo factor; solo para este entorno académico):

| Usuario | Contraseña | Correo | Rol en la app |
|---|---|---|---|
| `admin` | `Admin123!` | admin@WRIVAST.onmicrosoft.com | Admin: CRUD completo, cambio de estado y pestaña **"Mensajería (demo DLQ)"** |
| `cliente` | `Cliente123!` | cliente@WRIVAST.onmicrosoft.com | Usuario: consulta y crea reservas |

- La pestaña **Mensajería** (solo Admin) tiene un panel **"Probar exchange, bindings y las 3 colas"**: muestra en vivo (cada 2,5 s) los exchanges, los bindings reales y las colas con sus mensajes, consumidores, publicados, procesados (ACK) y TTL. Permite enviar un mensaje por el exchange con una routing key (el broker lo confirma y el binding lo enruta a su cola), enviar a las 3 colas, marcar `FORZAR_FALLO` para que caiga en la cola muerta o probar una routing key sin binding (el broker la devuelve). Debajo, dos botones envían `FORZAR_FALLO` a las colas muertas.
- **Swagger:** el botón *Obtener token* hace login contra Cognito, captura el JWT y lo aplica a todas las consultas
  (*Try it out → Execute*); además hay botones de **consulta rápida** del estado de cada cola con un clic. La API del
  administrador valida el JWT y exige el rol Admin (sin token responde 401; con el usuario `cliente`, 403).
- **Exchange topic y validadores:** además del exchange `direct`, `campuslab.eventos` (topic) enruta por patrón: `reserva.#` → `cola-eventos-reservas` y `catalogo.#` → `cola-eventos-catalogo`, cada una con su listener, DLX, TTL y cola muerta. El administrador expone validadores visibles en Swagger (etiqueta *Validacion*): `GET /api/rabbitmq/validacion/rutas` (las 14 rutas exigen JWT y las no declaradas devuelven 404, es decir, no hay ruta proxy), `GET /api/rabbitmq/validacion/colas` (listener activo, binding, DLX, TTL y cola muerta) y `POST /api/rabbitmq/validacion/colas/prueba` (publica un mensaje a cada cola y verifica que su listener lo consume sin enviarlo a la DLQ). Desde la consola: `./scripts/validar-ep3.sh [rutas|colas|prueba|todo]` y `./scripts/probar-topic.sh`.
- **API del administrador (códigos de respuesta):** valida el cuerpo con Bean Validation (nombres de 3 a 100 caracteres, sin espacios ni símbolos y sin el prefijo
  reservado `amq.`) y responde `{status, error, message, errores}`: **400** validación o nombre reservado, **404** cola o exchange inexistente (al consultar, borrar, purgar o crear
  un binding), **409** al crear una cola o exchange que ya existe. `POST /api/rabbitmq/queues` acepta `conDeadLetter: true` para crear también su cola muerta `<nombre>-dlq`
  enlazada al DLX. Las pruebas unitarias del administrador (`mvn test`) cubren estas reglas.
- El botón "Iniciar sesión con Microsoft" también existe (federación Entra ID → Cognito), pero el tenant de Microsoft
  tiene *Security defaults* y exige verificación en dos pasos; por eso la demostración usa el acceso directo.

### Rutas del API Gateway (CloudFormation, sin proxy)

28 rutas explícitas (negocio, RabbitMQ y Kafka), todas con el autorizador JWT de Cognito (`infra/cloudformation/api-gateway-rutas.yaml`) — ninguna ruta usa `{proxy+}` ni `ANY`, cada recurso/verbo tiene su propia integración:

| Ruta | Quién |
|---|---|
| `GET /api/me` | autenticado |
| `GET`, `POST /api/catalog/resources` · `GET`, `PUT`, `DELETE /api/catalog/resources/{id}` | lectura: autenticado · escritura: **Admin** |
| `GET`, `POST /api/bookings` · `GET`, `PUT`, `DELETE /api/bookings/{id}` | autenticado |
| `PUT /api/bookings/{id}/status` | **Admin** u **Operador** |
| `GET /api/rabbitmq/topologia` · `POST /api/rabbitmq/publicar` | **Admin** (van al administrador de RabbitMQ, puerto 8083) |
| `GET/POST /api/kafka/topics` · `GET/DELETE /api/kafka/topics/{nombre}` · `PATCH .../config` · `PATCH .../particiones` | **Admin** (van al administrador de Kafka, puerto 8084) |
| `GET /api/kafka/consumer-groups` · `GET /api/kafka/consumer-groups/{groupId}` | **Admin** (lag y balanceo por partición) |
| `POST /api/kafka/prueba/publicar` · `POST /api/kafka/prueba/carga` | **Admin** (casos prefabricados y generador de carga/lag) |
| `GET /api/reporteria/ventas` | **Admin** (va a `ms-campuslab-reporteria`, puerto 8085) |
| `GET /api/reporteria/auditoria` | **Admin** (va a `ms-campuslab-auditoria`, puerto 8087 — microservicio distinto de reportería) |

Códigos: **200/201/204** correcto · **400** esquema inválido (`nombre`, `rut` con formato `12345678-9` y dígito verificador válido (módulo 11), `fecha` ISO) ·
**401** sin token o inválido · **403** rol sin permiso.

---

## 2. Levantar todo en local

**Requisitos:** Java 17, Maven 3.9+, Node 20+, Docker con Compose, y Git Bash (Windows) o una terminal bash.

```bash
git clone https://github.com/WilliamsRT93/campuslab-caso2.git && cd campuslab-caso2

# 1) RabbitMQ: cluster de 2 nodos (panel en http://localhost:15672, admin / admin123)
cd infra/rabbitmq-cluster && docker compose up -d && cd ../..

# 1b) Kafka: Zookeeper + 2 brokers, y Kafka-UI (panel en http://localhost:8089)
cd infra/kafka-cluster && docker compose up -d && cd ../..
cd infra/kafka-ui      && docker compose up -d && cd ../..

# 2) Compilar los microservicios con Maven
./scripts/compilar-todo.sh                 # o, de a uno:  cd ms-campuslab-catalog && mvn spring-boot:run

# 3) Levantar los microservicios (una terminal cada uno; por defecto usan H2 en memoria, RabbitMQ y Kafka en localhost)
#    El administrador de RabbitMQ va PRIMERO: declara las colas, exchanges y bindings que necesita notify.
cd ms-campuslab-rabbitmq-admin  && SECURITY_ENABLED=false mvn spring-boot:run                # :8083
cd ms-campuslab-kafka-admin     && SECURITY_ENABLED=false mvn spring-boot:run                # :8084 (crear campuslab.ventas y campuslab.auditoria antes de publicar)
cd ms-campuslab-notify          && mvn spring-boot:run                                       # :8086 (único consumidor RabbitMQ)
cd ms-campuslab-reporteria      && SECURITY_ENABLED=false mvn spring-boot:run                # :8085 (solo consume campuslab.ventas)
cd ms-campuslab-auditoria       && SECURITY_ENABLED=false mvn spring-boot:run                # :8087 (solo consume campuslab.auditoria)
cd ms-campuslab-catalog         && mvn spring-boot:run                                       # :8081
cd ms-campuslab-bookings        && mvn spring-boot:run                                       # :8082
cd ms-campuslab-bff             && mvn spring-boot:run -Dspring-boot.run.profiles=local      # :8080 (sin validar JWT)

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
| **EC2 `campuslab-ec2`** (IP elástica `54.152.97.78`) | BFF `:8080`, catalog, bookings, notify y frontend (nginx con HTTPS) en Docker |
| **EC2 `campuslab-rabbitmq`** (IP elástica `184.192.138.186`) | Cluster RabbitMQ en Docker (`restart: unless-stopped`) y el administrador (`systemd`, `:8083`) |
| **EC2 `campuslab-kafka`** (IP elástica `54.198.193.63`, EP5) | Cluster Kafka (Zookeeper + 2 brokers), Kafka-UI (`:8089`), kafka-admin (`:8084`), reportería (`:8085`) y auditoría (`:8087`) en Docker |
| **RDS PostgreSQL** | bases `campuslab_bookings` y `campuslab_catalog` (visualizables con DBeaver) |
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
    ReporteriaBaseUrl=http://<IP-ELASTICA-EC2-KAFKA>:8085 \
    AuditoriaBaseUrl=http://<IP-ELASTICA-EC2-KAFKA>:8087
```

Otros archivos de despliegue: `infra/apps/compose.yml` (microservicios + frontend), `infra/rabbitmq-cluster/`
(`docker-compose.yml`, `rabbitmq.conf`, `rabbitmq-admin.service`), `infra/kafka-cluster/` (Zookeeper + brokers),
`infra/kafka-apps/` (kafka-admin, reportería, auditoría — `network_mode: host` hacia el clúster), `infra/kafka-ui/`,
`infra/cognito/` y `infra/apigateway/`.

---

## 4. Validar que las cargas llegan a las colas

Los scripts usan **solo bash y curl** (incluidos en Git Bash de Windows): sin Python, sin AWS CLI. Se ejecutan desde
la raíz del repositorio con **dos terminales**:

```bash
# Terminal 1 — listener de colas en vivo (cargas que entran, ACK de los workers y mensajes en las DLQ)
./ms-campuslab-rabbitmq-admin/monitor-colas.sh                      # por defecto apunta a AWS
./ms-campuslab-rabbitmq-admin/monitor-colas.sh localhost admin admin123   # contra RabbitMQ local

# Terminal 2 — CRUD completo por consola contra el API Gateway (login Cognito + 18 verificaciones)
./scripts/crud-consola.sh --dlq          # --dlq además fuerza un mensaje a cada cola muerta

# Prueba del exchange topic (reserva.# / catalogo.#)
./scripts/probar-topic.sh

# Validación de rutas (sin proxy), colas RabbitMQ (listener/binding/DLX/TTL/DLQ) y prueba de consumo real
./scripts/validar-ep3.sh todo
```

**Kafka (EP5):** desde Swagger del administrador (`:8084`) o por el API Gateway, con un token de Admin:

```bash
# Crear un tópico de negocio (particiones, factor de replicación, retención y cleanup policy)
curl -X POST "$API/api/kafka/topics" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"nombre":"campuslab.ventas","particiones":3,"factorReplicacion":2,"retencionMs":604800000,"cleanupPolicy":"delete"}'

# Caso prefabricado: venta válida -> debe aparecer en GET /api/reporteria/ventas
curl -X POST "$API/api/kafka/prueba/publicar" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"topicoLogico":"ventas","tipoCaso":"VALIDO"}'

# Generar carga para forzar y observar consumer lag (sube y luego vuelve a 0 a medida que se consume)
curl -X POST "$API/api/kafka/prueba/carga" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"topicoLogico":"ventas","cantidadMensajes":300,"tipoCaso":"MIXTO"}'
curl "$API/api/kafka/consumer-groups" -H "Authorization: Bearer $TOKEN"   # lagTotal por grupo y por partición
```

| Script | Para qué sirve |
|---|---|
| `ms-campuslab-rabbitmq-admin/monitor-colas.sh` | Muestra con colores e iconos cada **📥 carga**, cada **✅ ACK** y cada **💀 mensaje en cola muerta** (con su contenido) |
| `scripts/crud-consola.sh` | Login en Cognito y prueba de todas las rutas: CRUD de catálogo y reservas, 401, 403 y 400 |
| `scripts/probar-topic.sh` | Publica en el exchange topic con distintas routing keys y muestra a qué cola(s) enruta el broker |
| `scripts/validar-ep3.sh [rutas\|colas\|prueba\|todo]` | Valida que el API Gateway no tiene rutas proxy, y que cada cola RabbitMQ tiene listener, binding, DLX, TTL y DLQ (con prueba real de consumo) |
| `scripts/listener-ssh.sh colas\|logs\|estado` | Lo mismo **por SSH** en las EC2: monitor dentro del servidor, logs en vivo de los microservicios (productor, consumidor, ACK y DLQ) y foto del estado (requiere las claves `.pem` del equipo) |
| `scripts/compilar-todo.sh` | `mvn clean package` de los microservicios |

Colección Postman en `postman/` y guías en `docs/`.

---

## Estructura del repositorio

```
campuslab-caso2/
├── frontend-campuslab/            React + Vite + TypeScript (login Microsoft o usuario/contraseña, PKCE con Cognito)
├── ms-campuslab-bff/              BFF Spring Boot + Spring Security (valida JWT, roles y CORS)
├── ms-campuslab-catalog/          Catálogo (CRUD, JPA); SOLO publica (RabbitMQ y Kafka)
├── ms-campuslab-bookings/         Reservas (CRUD, validación); SOLO publica (RabbitMQ y Kafka)
├── ms-campuslab-notify/           Único consumidor RabbitMQ: notificaciones, documentos, auditoría y eventos
├── ms-campuslab-rabbitmq-admin/   Topología RabbitMQ (REST + Swagger con JWT) y monitor-colas.sh
├── ms-campuslab-kafka-admin/      Administrador de Kafka (REST + Swagger): tópicos, config, consumer groups, pruebas/carga (EP5)
├── ms-campuslab-reporteria/       Consumidor Kafka de `campuslab.ventas` (panel de ventas en tiempo real, EP5)
├── ms-campuslab-auditoria/        Consumidor Kafka de `campuslab.auditoria` (registro de auditoría, EP5)
├── scripts/                       crud-consola.sh, probar-topic.sh, validar-ep3.sh, listener-ssh.sh, compilar-todo.sh
├── infra/
│   ├── cloudformation/            EC2 + IP elástica, y rutas del API Gateway (CloudFormation)
│   ├── rabbitmq-cluster/          Cluster de 2 nodos (docker compose) y servicio systemd del administrador
│   ├── kafka-cluster/             Zookeeper + 2 brokers Kafka (docker compose, EP5)
│   ├── kafka-apps/                kafka-admin, reportería y auditoría (docker compose, EP5)
│   ├── kafka-ui/                  Panel visual de Kafka (docker compose separado, EP5)
│   ├── apps/                      docker-compose de los microservicios y el frontend para la EC2
│   ├── cognito/  apigateway/      Scripts de Cognito/Entra y del API Gateway (versión inicial, CLI)
├── postman/                       Colección de pruebas (200 / 400 / 401 / 403)
└── docs/                          Arquitectura, despliegue y demostración
```

## Tecnologías

Java 17 · Spring Boot 3.5 (Web, Data JPA, AMQP, Kafka, Security OAuth2 Resource Server, Validation, Actuator) ·
springdoc-openapi (Swagger) · RabbitMQ 3.12 (cluster) · Apache Kafka 7.6 + Zookeeper (cluster, EP5) · Kafka-UI (EP5) ·
PostgreSQL (RDS) / H2 · React + Vite + TypeScript · Amazon Cognito · Microsoft Entra ID · AWS API Gateway ·
CloudFormation · EC2 · Docker Compose · nginx.

## Notas

- El tráfico API Gateway → BFF/administradores viaja por HTTP (sin TLS); el frontend sí se sirve por HTTPS con un
  certificado autofirmado.
- Las credenciales de la tabla son de **demostración** de este entorno académico (AWS Academy); no se reutilizan en
  otros sistemas. Las claves de AWS, la contraseña de la base de datos y las claves SSH **no** se versionan.
- Las IP elásticas se mantienen mientras el laboratorio de AWS Academy esté activo; los stacks de CloudFormation
  tienen `DeletionPolicy: Retain` en las EC2 y las IP elásticas, así que borrar o reemplazar el stack nunca
  interrumpe el servicio ni cambia las IP.
- RabbitMQ y Kafka conviven: RabbitMQ para tareas/colas de trabajo (notificaciones, documentos), Kafka para
  streaming/analítica (ventas, auditoría) — ninguno reemplaza al otro.
