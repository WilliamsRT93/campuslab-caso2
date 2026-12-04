package cl.duoc.campuslab.auditoria.messaging;

import cl.duoc.campuslab.auditoria.config.KafkaTopicsProperties;
import cl.duoc.campuslab.auditoria.domain.EventoAuditoria;
import cl.duoc.campuslab.auditoria.dto.ReservaEventoDto;
import cl.duoc.campuslab.auditoria.repository.EventoAuditoriaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * CONSUMIDOR del ciclo de vida de la reserva: SOLO lee el topico campuslab.reservas (productor
 * real: ms-campuslab-reservas). Nunca publica en ESE mismo topico -- regla de diseno (productor
 * y consumidor de un mismo flujo nunca son el mismo microservicio). Vive en su propio
 * microservicio, con su propio consumer group, separado de ms-campuslab-reportes -- ambos leen
 * el MISMO topico (fuente unica de verdad) pero cada uno para un proposito distinto: reportes
 * genera KPIs de ocupacion, auditoria deja la traza de quien hizo que y cuando.
 *
 * Ademas, tras persistir, republica un resumen COMPACTADO en campuslab.audit.timeline (key =
 * reservaId): ese topico es un segundo flujo, distinto del que consume, asi que esta clase SI
 * puede producirlo sin violar la regla de diseno.
 */
@Component
public class AuditoriaEventosListener {

    private static final Logger log = LoggerFactory.getLogger(AuditoriaEventosListener.class);

    private final EventoAuditoriaRepository repository;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<Object, Object> kafkaTemplate;
    private final KafkaTopicsProperties props;

    public AuditoriaEventosListener(EventoAuditoriaRepository repository, ObjectMapper objectMapper,
            KafkaTemplate<Object, Object> kafkaTemplate, KafkaTopicsProperties props) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.kafkaTemplate = kafkaTemplate;
        this.props = props;
    }

    @KafkaListener(topics = "${campuslab.kafka.topico-reservas}", groupId = "${campuslab.kafka.consumer-group-auditoria}")
    public void escuchar(String payload) {
        ReservaEventoDto evento = parsear(payload);
        guardar(evento);
        log.info("📝 Auditoria registrada -> reserva #{} estado={} producto #{}",
                evento.reservaId(), evento.estado(), evento.productoId());
        publicarEnTimeline(evento);
    }

    /** Payload mal formado = error NO recuperable: no tiene sentido reintentar, va directo a la DLT. */
    private ReservaEventoDto parsear(String payload) {
        try {
            return objectMapper.readValue(payload, ReservaEventoDto.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Payload de reserva invalido: " + ex.getMessage(), ex);
        }
    }

    /** Un fallo de BD es transitorio: se reintenta (backoff fijo) antes de ir a la DLT. */
    private void guardar(ReservaEventoDto evento) {
        try {
            repository.save(new EventoAuditoria(evento.reservaId(), evento.nombre(), evento.rut(),
                    evento.fecha(), evento.productoId(), evento.estado()));
        } catch (DataAccessException ex) {
            throw new ErrorRecuperableException("No se pudo guardar el evento de auditoria (BD no disponible)", ex);
        }
    }

    /**
     * campuslab.audit.timeline es compact: Kafka conserva solo el ULTIMO mensaje por key
     * (key=reservaId), asi que este topico siempre refleja el estado VIGENTE de cada reserva,
     * sin guardar el historial completo. Un fallo al publicar aqui NO reintenta el mensaje
     * original de campuslab.reservas (ya esta persistido en la BD); solo se registra el error.
     */
    private void publicarEnTimeline(ReservaEventoDto evento) {
        try {
            String json = objectMapper.writeValueAsString(evento);
            kafkaTemplate.send(props.topicoAuditTimeline(), String.valueOf(evento.reservaId()), json)
                    .whenComplete((resultado, error) -> {
                        if (error != null) {
                            log.error("❌ No se pudo publicar en audit.timeline para reserva #{}: {}",
                                    evento.reservaId(), error.getMessage());
                        } else {
                            log.info("🕒 Timeline actualizado -> topico={} particion={} offset={} reserva #{}",
                                    props.topicoAuditTimeline(), resultado.getRecordMetadata().partition(),
                                    resultado.getRecordMetadata().offset(), evento.reservaId());
                        }
                    });
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.error("❌ No se pudo serializar el evento de timeline para reserva #{}: {}", evento.reservaId(), e.getMessage());
        }
    }
}
