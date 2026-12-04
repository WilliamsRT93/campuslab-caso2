package cl.duoc.campuslab.reservas.messaging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cl.duoc.campuslab.reservas.EstadoReserva;
import cl.duoc.campuslab.reservas.Reserva;
import cl.duoc.campuslab.reservas.config.KafkaMessagingProperties;
import cl.duoc.campuslab.reservas.config.RabbitMessagingProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/**
 * Verifica que, ademas de RabbitMQ, cada reserva creada se publique como evento tipado en el
 * topico Kafka de reservas -- sin tocar la logica ya probada de RabbitMQ.
 */
class ReservaEventPublisherTest {

    private static final RabbitMessagingProperties RABBIT_PROPS = new RabbitMessagingProperties(
            "cmd.direct", "q.cmd.email", "q.cmd.prep", "q.cmd.voucher",
            "email.send", "prep.ticket", "voucher.gen");

    private static final KafkaMessagingProperties KAFKA_PROPS = new KafkaMessagingProperties("campuslab.reservas");

    @SuppressWarnings("unchecked")
    private KafkaTemplate<String, String> kafkaTemplateQueResponde(long id) {
        KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
        SendResult<String, String> sendResult = new SendResult<>(
                new org.apache.kafka.clients.producer.ProducerRecord<>("campuslab.reservas", String.valueOf(id), "{}"),
                new RecordMetadata(new TopicPartition("campuslab.reservas", 0), 0, 0, 0, 0, 0));
        when(kafkaTemplate.send(eq("campuslab.reservas"), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(sendResult));
        return kafkaTemplate;
    }

    @Test
    void publicaElEventoDeReservaEnElTopicoKafkaConfigurado() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde(42L);

        ReservaEventPublisher publisher = new ReservaEventPublisher(
                rabbitTemplate, RABBIT_PROPS, kafkaTemplate, KAFKA_PROPS, new ObjectMapper());

        Reserva reserva = new Reserva("Juan Perez", "11111111-1", LocalDateTime.of(2026, 11, 20, 10, 0),
                5L, EstadoReserva.SOLICITADA);
        reserva.setId(42L);

        publisher.publicarReservaCreada(reserva);

        verify(kafkaTemplate).send(eq("campuslab.reservas"), eq("42"), argThatContieneLaReserva());
        verify(rabbitTemplate).convertAndSend(eq("cmd.direct"), eq("email.send"), any(String.class), any(org.springframework.amqp.rabbit.connection.CorrelationData.class));
        verify(rabbitTemplate).convertAndSend(eq("cmd.direct"), eq("prep.ticket"), any(String.class), any(org.springframework.amqp.rabbit.connection.CorrelationData.class));
    }

    private static String argThatContieneLaReserva() {
        return org.mockito.ArgumentMatchers.argThat(json ->
                json.contains("\"reservaId\":42") && json.contains("\"estado\":\"SOLICITADA\""));
    }

    @Test
    void publicaVoucherEnRabbitYEnKafkaCuandoPasaAAprobada() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde(42L);

        ReservaEventPublisher publisher = new ReservaEventPublisher(
                rabbitTemplate, RABBIT_PROPS, kafkaTemplate, KAFKA_PROPS, new ObjectMapper());

        Reserva reserva = new Reserva("Juan Perez", "11111111-1", LocalDateTime.of(2026, 11, 20, 10, 0),
                5L, EstadoReserva.APROBADA);
        reserva.setId(42L);

        publisher.publicarCambioEstado(reserva);

        verify(kafkaTemplate).send(eq("campuslab.reservas"), eq("42"), org.mockito.ArgumentMatchers.argThat(
                (String json) -> json.contains("\"estado\":\"APROBADA\"")));
        verify(rabbitTemplate).convertAndSend(eq("cmd.direct"), eq("voucher.gen"), any(String.class), any(org.springframework.amqp.rabbit.connection.CorrelationData.class));
    }

    @Test
    void noPublicaVoucherCuandoPasaAEnUso() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde(42L);

        ReservaEventPublisher publisher = new ReservaEventPublisher(
                rabbitTemplate, RABBIT_PROPS, kafkaTemplate, KAFKA_PROPS, new ObjectMapper());

        Reserva reserva = new Reserva("Juan Perez", "11111111-1", LocalDateTime.of(2026, 11, 20, 10, 0),
                5L, EstadoReserva.EN_USO);
        reserva.setId(42L);

        publisher.publicarCambioEstado(reserva);

        verify(kafkaTemplate).send(eq("campuslab.reservas"), eq("42"), any());
        verifyNoInteractions(rabbitTemplate);
    }
}
