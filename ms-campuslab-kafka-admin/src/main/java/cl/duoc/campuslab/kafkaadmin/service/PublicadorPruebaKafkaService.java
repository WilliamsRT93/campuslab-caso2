package cl.duoc.campuslab.kafkaadmin.service;

import cl.duoc.campuslab.kafkaadmin.config.KafkaAdminProperties;
import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaResponse;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaResponse;
import cl.duoc.campuslab.kafkaadmin.exception.SolicitudInvalidaException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

/**
 * Casos de prueba prefabricados (Swagger "Try it out"): publica un evento de RESERVA valido
 * (debe verse en segundos en el panel de reportes Y en el registro de auditoria -- ambos
 * consumen el mismo topico) o MALFORMADO (debe terminar en el topico .dlt de cada consumidor)
 * en campuslab.reservas. Pensado para demostrar el flujo completo de punta a punta sin tener
 * que crear una reserva real desde el frontend.
 */
@Service
public class PublicadorPruebaKafkaService {

    private static final long ESPERA_SEGUNDOS = 10;
    private static final long ESPERA_CARGA_SEGUNDOS = 60;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaAdminProperties props;

    public PublicadorPruebaKafkaService(KafkaTemplate<String, String> kafkaTemplate, KafkaAdminProperties props) {
        this.kafkaTemplate = kafkaTemplate;
        this.props = props;
    }

    private KafkaAdminProperties.TopicoConfig configDelTopicoDePrueba() {
        KafkaAdminProperties.TopicoConfig config = props.configPara(props.topicoPrueba());
        if (config == null) {
            throw new SolicitudInvalidaException("No hay un topico configurado para '" + props.topicoPrueba() + "'");
        }
        return config;
    }

    public PublicarPruebaKafkaResponse publicar(PublicarPruebaKafkaRequest request) {
        KafkaAdminProperties.TopicoConfig config = configDelTopicoDePrueba();
        boolean malformado = "MALFORMADO".equals(request.tipoCaso());
        String payload = malformado ? construirPayloadMalformado() : construirPayloadValido(System.nanoTime());
        String clave = UUID.randomUUID().toString();

        try {
            SendResult<String, String> resultado = kafkaTemplate.send(config.nombre(), clave, payload)
                    .get(ESPERA_SEGUNDOS, TimeUnit.SECONDS);
            String detalle = malformado
                    ? "Payload malformado publicado a proposito. Los consumidores (ms-campuslab-reportes y "
                      + "ms-campuslab-auditoria) lo rechazaran como error NO recuperable y terminara en '"
                      + config.nombre() + ".<consumidor>.dlt' -- no debe aparecer una fila nueva en ninguno "
                      + "de los dos paneles."
                    : "Payload valido publicado. Deberia aparecer una fila nueva en GET /api/reportes/reservas "
                      + "Y en GET /api/auditoria en los proximos segundos (el mismo mensaje alimenta ambos).";
            return new PublicarPruebaKafkaResponse(config.nombre(), payload,
                    resultado.getRecordMetadata().partition(), resultado.getRecordMetadata().offset(), detalle);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SolicitudInvalidaException("Publicacion interrumpida");
        } catch (ExecutionException | TimeoutException e) {
            throw new SolicitudInvalidaException("Kafka no confirmo la publicacion de prueba: " + e.getMessage());
        }
    }

    /**
     * Prueba de carga configurable (boton "Generar carga" del frontend): publica
     * "cantidadMensajes" eventos EN BURST (sin esperar la confirmacion de cada uno antes de
     * enviar el siguiente) para que el consumer lag suba de forma visible en
     * GET /api/kafka/consumer-groups mientras ms-campuslab-reportes y ms-campuslab-auditoria los
     * procesan, y vuelva a 0 segundos despues. "tipoCaso" elige la mezcla: VALIDO (todos
     * validos), MALFORMADO (todos terminan en el topico .dlt) o MIXTO (alterna uno y uno,
     * mitad validos/mitad malformados).
     */
    public GenerarCargaResponse generarCarga(GenerarCargaRequest request) {
        KafkaAdminProperties.TopicoConfig config = configDelTopicoDePrueba();
        int cantidad = request.cantidadMensajes();
        String tipoCaso = request.tipoCaso() == null ? "VALIDO" : request.tipoCaso();
        long inicio = System.currentTimeMillis();

        int validos = 0;
        int malformados = 0;
        long semillaBase = System.nanoTime();
        List<CompletableFuture<SendResult<String, String>>> envios = new ArrayList<>(cantidad);
        for (int i = 0; i < cantidad; i++) {
            boolean publicarMalformado = switch (tipoCaso) {
                case "MALFORMADO" -> true;
                case "MIXTO" -> i % 2 == 1;
                default -> false;
            };
            // semillaBase + i: unico por mensaje dentro del burst (cantidad <= 2000 < 100000,
            // asi que nunca colisiona el modulo usado en construirPayloadValido).
            String payload = publicarMalformado ? construirPayloadMalformado() : construirPayloadValido(semillaBase + i);
            if (publicarMalformado) {
                malformados++;
            } else {
                validos++;
            }
            envios.add(kafkaTemplate.send(config.nombre(), UUID.randomUUID().toString(), payload));
        }

        try {
            CompletableFuture.allOf(envios.toArray(CompletableFuture[]::new))
                    .get(ESPERA_CARGA_SEGUNDOS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SolicitudInvalidaException("Generacion de carga interrumpida");
        } catch (ExecutionException | TimeoutException e) {
            throw new SolicitudInvalidaException("Kafka no confirmo toda la carga de prueba: " + e.getMessage());
        }

        long duracionMs = System.currentTimeMillis() - inicio;
        String detalle = "Se publicaron " + cantidad + " mensajes en '" + config.nombre() + "' (" + validos
                + " validos, " + malformados + " malformados) en " + duracionMs + " ms. Revise el consumer lag "
                + "en el panel de topologia: debe subir y luego volver a 0 a medida que ms-campuslab-reportes y "
                + "ms-campuslab-auditoria los procesan; los malformados deben terminar en el topico .dlt de cada uno.";
        return new GenerarCargaResponse(config.nombre(), cantidad, validos, malformados, duracionMs, detalle);
    }

    /**
     * idUnico identifica cada mensaje de prueba (reservaId simulado). Debe ser distinto en cada
     * llamada -- un burst de miles de mensajes en el mismo milisegundo con
     * System.currentTimeMillis() generaba IDs repetidos entre filas sin relacion (bug real:
     * reservas "distintas" con el mismo numero). El llamador pasa System.nanoTime() (+ i en el
     * burst) para garantizar unicidad.
     */
    private String construirPayloadValido(long idUnico) {
        Instant ahora = Instant.now();
        long id = Math.floorMod(idUnico, 100000L);
        return """
                {"reservaId": %d, "nombre": "Prueba Swagger", "rut": "11111111-1", \
                "fecha": "%s", "productoId": 1, "estado": "SOLICITADA"}"""
                .formatted(id, ahora);
    }

    /** JSON deliberadamente invalido (falta cerrar llave): el parseo del consumidor debe fallar. */
    private String construirPayloadMalformado() {
        return "{\"malformado\": true, \"origen\": \"swagger-reservas\", \"sinCerrar\": true";
    }
}
