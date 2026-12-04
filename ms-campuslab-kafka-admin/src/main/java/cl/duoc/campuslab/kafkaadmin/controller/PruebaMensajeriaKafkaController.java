package cl.duoc.campuslab.kafkaadmin.controller;

import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaResponse;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaResponse;
import cl.duoc.campuslab.kafkaadmin.service.PublicadorPruebaKafkaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Casos de prueba PREFABRICADOS, elegibles desde el boton "Try it out" de Swagger (dropdown de
 * ejemplos): publican un evento de reserva real en campuslab.reservas, valido o deliberadamente
 * malformado, para demostrar en vivo el flujo completo Swagger -> Kafka -> ms-campuslab-reportes
 * Y ms-campuslab-auditoria a la vez (ambos leen el mismo topico), incluyendo el camino de error
 * hacia la DLT.
 */
@RestController
@RequestMapping("/api/kafka/prueba")
@Tag(name = "Casos de prueba Kafka", description = "Publicar eventos de reserva de ejemplo (validos o con error) y ver el resultado en reportes/auditoria")
public class PruebaMensajeriaKafkaController {

    private final PublicadorPruebaKafkaService publicador;

    public PruebaMensajeriaKafkaController(PublicadorPruebaKafkaService publicador) {
        this.publicador = publicador;
    }

    @Operation(summary = "Publicar un caso de prueba prefabricado (reserva valida/malformada)",
            description = "Elija uno de los 2 casos listos del dropdown de ejemplos. El caso VALIDO debe "
                    + "aparecer segundos despues en GET /api/reportes/reservas Y en GET /api/auditoria a la "
                    + "vez. El caso MALFORMADO debe terminar en el topico .dlt de cada consumidor sin generar "
                    + "una fila nueva.")
    @PostMapping(value = "/publicar", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PublicarPruebaKafkaResponse publicar(
            @Valid @org.springframework.web.bind.annotation.RequestBody
            @RequestBody(content = @Content(examples = {
                    @ExampleObject(name = "Reserva valida",
                            summary = "Publica una reserva valida -> debe aparecer en el panel de reportes Y en auditoria",
                            value = "{\"tipoCaso\": \"VALIDO\"}"),
                    @ExampleObject(name = "Reserva malformada",
                            summary = "Publica un payload invalido en campuslab.reservas -> debe terminar en la DLT de cada consumidor",
                            value = "{\"tipoCaso\": \"MALFORMADO\"}")
            }))
            PublicarPruebaKafkaRequest request) {
        return publicador.publicar(request);
    }

    @Operation(summary = "Generar una carga configurable de mensajes para forzar consumer lag",
            description = "Publica 'cantidadMensajes' eventos de reserva EN BURST en campuslab.reservas, sin "
                    + "esperar la confirmacion de cada uno antes de enviar el siguiente. 'tipoCaso' elige la "
                    + "mezcla: VALIDO (todos validos), MALFORMADO (todos terminan en el topico .dlt) o MIXTO "
                    + "(mitad validos, mitad malformados, alternados). Usado por el boton 'Generar carga' del "
                    + "panel de reportes/auditoria para que el consumer lag suba de forma visible y luego "
                    + "vuelva a 0 a medida que los procesan.")
    @PostMapping(value = "/carga", consumes = MediaType.APPLICATION_JSON_VALUE)
    public GenerarCargaResponse generarCarga(
            @Valid @org.springframework.web.bind.annotation.RequestBody
            @RequestBody(content = @Content(examples = {
                    @ExampleObject(name = "200 mensajes validos",
                            value = "{\"cantidadMensajes\": 200, \"tipoCaso\": \"VALIDO\"}"),
                    @ExampleObject(name = "200 mensajes malformados -> todos a la DLT",
                            value = "{\"cantidadMensajes\": 200, \"tipoCaso\": \"MALFORMADO\"}"),
                    @ExampleObject(name = "500 mensajes mixtos (mitad validos, mitad a la DLT)",
                            value = "{\"cantidadMensajes\": 500, \"tipoCaso\": \"MIXTO\"}")
            }))
            GenerarCargaRequest request) {
        return publicador.generarCarga(request);
    }
}
