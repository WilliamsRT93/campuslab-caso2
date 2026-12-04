package cl.duoc.campuslab.kafkaadmin.controller;

import cl.duoc.campuslab.kafkaadmin.dto.ActualizarConfigTopicoRequest;
import cl.duoc.campuslab.kafkaadmin.dto.ConsumerGroupResponse;
import cl.duoc.campuslab.kafkaadmin.dto.CrearTopicoRequest;
import cl.duoc.campuslab.kafkaadmin.dto.TopicoResponse;
import cl.duoc.campuslab.kafkaadmin.service.KafkaAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API REST para administrar topicos y consumer groups de Kafka en caliente: crear, modificar,
 * eliminar e inspeccionar (rubrica EP5: microservicio administrador de Kafka). Documentada con
 * Swagger/OpenAPI, visible en /swagger-ui.html.
 */
@RestController
@RequestMapping("/api/kafka")
@Validated
@Tag(name = "Administracion Kafka", description = "Gestion dinamica de topicos y consumer groups")
public class KafkaAdminController {

    private final KafkaAdminService kafkaAdminService;

    public KafkaAdminController(KafkaAdminService kafkaAdminService) {
        this.kafkaAdminService = kafkaAdminService;
    }

    @Operation(summary = "Crear un topico nuevo",
            description = "### Como llenarlo (paso a paso)\n"
                    + "1. Click **Try it out**.\n"
                    + "2. En el desplegable **Examples** (arriba del cuadro de texto) elegir **\"1. Topico nuevo\"**.\n"
                    + "3. En el cuadro de texto, cambiar SOLO el valor de `nombre` por el que se quiera usar "
                    + "(dejar `particiones` y `factorReplicacion` como estan).\n"
                    + "4. Click **Execute**.\n\n"
                    + "### Campos\n"
                    + "- `nombre` **(obligatorio)** -- letras, numeros, puntos y guiones.\n"
                    + "- `particiones` **(obligatorio)** -- usar `3` en este proyecto.\n"
                    + "- `factorReplicacion` **(obligatorio)** -- usar `3` en este proyecto (hay 3 brokers Kafka).\n"
                    + "- `retencionMs` y `cleanupPolicy` *(opcionales)* -- si se omiten, el topico hereda la "
                    + "configuracion por defecto del broker.\n\n"
                    + "### Respuestas\n"
                    + "- **201** creado.\n"
                    + "- **409** el nombre ya existe -- los ejemplos 2 y 3 (reservas y audit.timeline) son A "
                    + "PROPOSITO para mostrar este caso, no es un error.\n"
                    + "- **400** nombre invalido o particiones/factorReplicacion fuera de rango.")
    @PostMapping("/topics")
    public ResponseEntity<String> crearTopico(
            @Valid @org.springframework.web.bind.annotation.RequestBody
            @RequestBody(content = @Content(examples = {
                    @ExampleObject(name = "1. Topico nuevo (recomendado: cambiar el nombre y Execute)",
                            summary = "Minimo necesario -- usar este para crear un topico de verdad en la demo",
                            value = "{\"nombre\": \"campuslab.mi-topico\", \"particiones\": 3, \"factorReplicacion\": 3}"),
                    @ExampleObject(name = "2. Topico de reservas (YA EXISTE -- a proposito, para ver el 409)",
                            summary = "Fuente unica de verdad: la consumen ms-campuslab-reportes y ms-campuslab-auditoria",
                            value = "{\"nombre\": \"campuslab.reservas\", \"particiones\": 3, \"factorReplicacion\": 3, "
                                    + "\"retencionMs\": 2592000000, \"cleanupPolicy\": \"delete\"}"),
                    @ExampleObject(name = "3. Topico audit.timeline (YA EXISTE -- a proposito, para ver el 409)",
                            summary = "Compactado: solo el ultimo estado por reserva, lo produce ms-campuslab-auditoria",
                            value = "{\"nombre\": \"campuslab.audit.timeline\", \"particiones\": 3, \"factorReplicacion\": 3, "
                                    + "\"retencionMs\": 1209600000, \"cleanupPolicy\": \"compact\"}")
            }))
            CrearTopicoRequest request) {
        kafkaAdminService.crearTopico(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body("Topico '" + request.nombre() + "' creado exitosamente (particiones=" + request.particiones()
                        + ", factorReplicacion=" + request.factorReplicacion() + ")");
    }

    @Operation(summary = "Listar todos los topicos con su configuracion")
    @GetMapping("/topics")
    public ResponseEntity<List<TopicoResponse>> listarTopicos() {
        return ResponseEntity.ok(kafkaAdminService.listarTopicos());
    }

    @Operation(summary = "Obtener informacion de un topico (particiones, replicas, retencion, cleanup policy)")
    @GetMapping("/topics/{nombre}")
    public ResponseEntity<TopicoResponse> obtenerTopico(@PathVariable String nombre) {
        return ResponseEntity.ok(kafkaAdminService.obtenerTopico(nombre));
    }

    @Operation(summary = "Eliminar un topico")
    @DeleteMapping("/topics/{nombre}")
    public ResponseEntity<String> eliminarTopico(@PathVariable String nombre) {
        kafkaAdminService.eliminarTopico(nombre);
        return ResponseEntity.ok("Topico '" + nombre + "' eliminado");
    }

    @Operation(summary = "Actualizar retencion y/o cleanup policy de un topico existente")
    @PatchMapping("/topics/{nombre}/config")
    public ResponseEntity<String> actualizarConfiguracion(@PathVariable String nombre,
            @Valid @org.springframework.web.bind.annotation.RequestBody ActualizarConfigTopicoRequest request) {
        kafkaAdminService.actualizarConfiguracion(nombre, request);
        return ResponseEntity.ok("Configuracion del topico '" + nombre + "' actualizada");
    }

    @Operation(summary = "Aumentar el numero de particiones de un topico (Kafka no permite reducirlas)")
    @PatchMapping("/topics/{nombre}/particiones")
    public ResponseEntity<String> aumentarParticiones(@PathVariable String nombre,
            @RequestParam @Min(1) int nuevoTotal) {
        kafkaAdminService.aumentarParticiones(nombre, nuevoTotal);
        return ResponseEntity.ok("Topico '" + nombre + "' ahora tiene " + nuevoTotal + " particiones");
    }

    @Operation(summary = "Listar todos los consumer groups activos",
            description = "Un consumer group es el conjunto de instancias de un microservicio que se reparten las "
                    + "particiones de un topico (balanceo de carga + resiliencia: si una instancia cae, las demas "
                    + "se quedan con sus particiones). En este proyecto cada microservicio consumidor tiene su "
                    + "propio grupo, AUNQUE ambos lean el MISMO topico (campuslab.reservas, fuente unica de "
                    + "verdad): 'reportes-reservas' (ms-campuslab-reportes) y 'auditoria-reservas' "
                    + "(ms-campuslab-auditoria). El campo 'lagTotal' es cuantos mensajes ya se publicaron pero el "
                    + "grupo todavia no proceso -- subir con el boton de 'Generar carga' del panel de reportes y "
                    + "ver como baja solo a medida que el consumidor los procesa.")
    @GetMapping("/consumer-groups")
    public ResponseEntity<List<ConsumerGroupResponse>> listarConsumerGroups() {
        return ResponseEntity.ok(kafkaAdminService.listarConsumerGroups());
    }

    @Operation(summary = "Inspeccionar un consumer group (miembros, topicos asignados, estado, lag por particion)")
    @GetMapping("/consumer-groups/{groupId}")
    public ResponseEntity<ConsumerGroupResponse> describirConsumerGroup(@PathVariable String groupId) {
        return ResponseEntity.ok(kafkaAdminService.describirConsumerGroup(groupId));
    }
}
