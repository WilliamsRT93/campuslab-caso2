package cl.duoc.campuslab.reportes.messaging;

import cl.duoc.campuslab.reportes.domain.ReporteReserva;
import cl.duoc.campuslab.reportes.dto.ReservaEventoDto;
import cl.duoc.campuslab.reportes.repository.ReporteReservaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * CONSUMIDOR del dominio reservas: SOLO lee el topico campuslab.reservas (productor real:
 * ms-campuslab-bookings). Nunca publica en este mismo topico -- regla de diseno de EP5
 * (productor y consumidor de un mismo flujo nunca son el mismo microservicio).
 * Alimenta el panel de reportes de reservas en tiempo real.
 */
@Component
public class ReservasEventosListener {

    private static final Logger log = LoggerFactory.getLogger(ReservasEventosListener.class);

    private final ReporteReservaRepository repository;
    private final ObjectMapper objectMapper;

    public ReservasEventosListener(ReporteReservaRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "${campuslab.kafka.topics.reservas}", groupId = "${campuslab.kafka.consumer-groups.reservas}")
    public void escuchar(String payload) {
        ReservaEventoDto evento = parsear(payload);
        guardar(evento);
        log.info("📊 Reserva registrada en el panel -> reserva #{} estado={} producto #{}",
                evento.reservaId(), evento.estado(), evento.productoId());
    }

    /** Payload mal formado = error NO recuperable: no tiene sentido reintentar, va directo a la DLT. */
    private ReservaEventoDto parsear(String payload) {
        try {
            return objectMapper.readValue(payload, ReservaEventoDto.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Payload de reserva invalido: " + ex.getMessage(), ex);
        }
    }

    /** Un fallo de BD es transitorio: se reintenta antes de ir a la DLT. */
    private void guardar(ReservaEventoDto evento) {
        try {
            repository.save(new ReporteReserva(evento.reservaId(), evento.nombre(), evento.rut(),
                    evento.fecha(), evento.productoId(), evento.estado()));
        } catch (DataAccessException ex) {
            throw new ErrorRecuperableException("No se pudo guardar el reporte de reserva (BD no disponible)", ex);
        }
    }
}
