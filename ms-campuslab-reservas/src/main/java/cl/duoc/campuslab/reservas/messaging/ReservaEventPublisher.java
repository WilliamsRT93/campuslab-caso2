package cl.duoc.campuslab.reservas.messaging;

import cl.duoc.campuslab.reservas.EstadoReserva;
import cl.duoc.campuslab.reservas.Reserva;
import cl.duoc.campuslab.reservas.config.KafkaMessagingProperties;
import cl.duoc.campuslab.reservas.config.RabbitMessagingProperties;
import cl.duoc.campuslab.reservas.dto.ReservaEventoDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * PRODUCTOR de mensajes. Tras crear una reserva, publica dos eventos al exchange cmd.direct:
 * uno para que el worker de email avise al estudiante, y otro para que el worker de
 * preparacion genere el ticket para el tecnico. Cuando la reserva pasa a APROBADA o DEVUELTA
 * publica ademas un voucher (comprobante). Tambien publica el evento de la reserva en Kafka
 * -- este microservicio SOLO produce, nunca consume lo que el mismo publica (regla de diseno).
 *
 * Esta clase NO conoce nombres de colas/topicos en crudo -- todo viene de
 * RabbitMessagingProperties/KafkaMessagingProperties (centralizados en application.yml).
 */
@Service
public class ReservaEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ReservaEventPublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final RabbitMessagingProperties props;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaMessagingProperties kafkaProps;
    private final ObjectMapper objectMapper;

    public ReservaEventPublisher(RabbitTemplate rabbitTemplate, RabbitMessagingProperties props,
            KafkaTemplate<String, String> kafkaTemplate, KafkaMessagingProperties kafkaProps,
            ObjectMapper objectMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.props = props;
        this.kafkaTemplate = kafkaTemplate;
        this.kafkaProps = kafkaProps;
        this.objectMapper = objectMapper;
    }

    public void publicarReservaCreada(Reserva reserva) {
        String payload = construirPayload(reserva);

        rabbitTemplate.convertAndSend(props.exchange(), props.routingKeyEmail(), payload,
                new CorrelationData("reserva-" + reserva.getId() + "-email"));
        log.info("✅ Evento publicado -> {} (routingKey={}) para reserva #{}",
                props.queueEmail(), props.routingKeyEmail(), reserva.getId());

        rabbitTemplate.convertAndSend(props.exchange(), props.routingKeyPrep(), payload,
                new CorrelationData("reserva-" + reserva.getId() + "-prep"));
        log.info("✅ Evento publicado -> {} (routingKey={}) para reserva #{}",
                props.queuePrep(), props.routingKeyPrep(), reserva.getId());

        publicarEnKafka(reserva);
    }

    /**
     * Cuando cambia el ESTADO de una reserva ya existente: siempre se publica en Kafka (para
     * que el panel de reportes y el registro de auditoria reflejen el estado vigente), y si el
     * nuevo estado es APROBADA o DEVUELTA se publica ademas un voucher/comprobante a RabbitMQ.
     */
    public void publicarCambioEstado(Reserva reserva) {
        if (reserva.getEstado() == EstadoReserva.APROBADA || reserva.getEstado() == EstadoReserva.DEVUELTA) {
            String payload = construirPayload(reserva);
            rabbitTemplate.convertAndSend(props.exchange(), props.routingKeyVoucher(), payload,
                    new CorrelationData("reserva-" + reserva.getId() + "-voucher-" + reserva.getEstado()));
            log.info("🎫 Evento publicado -> {} (routingKey={}) para reserva #{} (estado={})",
                    props.queueVoucher(), props.routingKeyVoucher(), reserva.getId(), reserva.getEstado());
        }
        publicarEnKafka(reserva);
    }

    /** Kafka: estado de la reserva en tiempo real para el panel de reportes de ms-campuslab-reportes. */
    private void publicarEnKafka(Reserva reserva) {
        ReservaEventoDto evento = new ReservaEventoDto(reserva.getId(), reserva.getNombre(), reserva.getRut(),
                String.valueOf(reserva.getFecha()), reserva.getProductoId(), reserva.getEstado().name());
        try {
            String json = objectMapper.writeValueAsString(evento);
            kafkaTemplate.send(kafkaProps.topicoReservas(), String.valueOf(reserva.getId()), json)
                    .whenComplete((resultado, error) -> {
                        if (error != null) {
                            log.error("❌ No se pudo publicar el evento de reserva en Kafka para reserva #{}: {}",
                                    reserva.getId(), error.getMessage());
                        } else {
                            log.info("📈 Evento de reserva publicado -> topico={} particion={} offset={} reserva #{}",
                                    kafkaProps.topicoReservas(), resultado.getRecordMetadata().partition(),
                                    resultado.getRecordMetadata().offset(), reserva.getId());
                        }
                    });
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.error("❌ No se pudo serializar el evento de reserva para reserva #{}: {}", reserva.getId(), e.getMessage());
        }
    }

    private String construirPayload(Reserva reserva) {
        return "Reserva #" + reserva.getId()
                + " | nombre=" + reserva.getNombre()
                + " | rut=" + reserva.getRut()
                + " | fecha=" + reserva.getFecha()
                + " | productoId=" + reserva.getProductoId()
                + " | estado=" + reserva.getEstado();
    }
}
