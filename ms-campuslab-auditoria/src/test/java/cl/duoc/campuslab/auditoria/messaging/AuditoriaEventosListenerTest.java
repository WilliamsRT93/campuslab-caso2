package cl.duoc.campuslab.auditoria.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cl.duoc.campuslab.auditoria.config.KafkaTopicsProperties;
import cl.duoc.campuslab.auditoria.repository.EventoAuditoriaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@DataJpaTest
class AuditoriaEventosListenerTest {

    @Autowired
    private EventoAuditoriaRepository repository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final KafkaTopicsProperties PROPS = new KafkaTopicsProperties(
            "campuslab.reservas", "campuslab.audit.timeline", "auditoria-reservas", 3, 1000L);

    @SuppressWarnings("unchecked")
    private KafkaTemplate<Object, Object> kafkaTemplateQueResponde() {
        KafkaTemplate<Object, Object> kafkaTemplate = mock(KafkaTemplate.class);
        SendResult<Object, Object> sendResult = new SendResult<>(
                new ProducerRecord<>("campuslab.audit.timeline", "9", "{}"),
                new RecordMetadata(new TopicPartition("campuslab.audit.timeline", 0), 0, 0, 0, 0, 0));
        when(kafkaTemplate.send(any(String.class), any(), any())).thenReturn(CompletableFuture.completedFuture(sendResult));
        return kafkaTemplate;
    }

    @Test
    void guardaUnEventoDeReservaValido() {
        AuditoriaEventosListener listener = new AuditoriaEventosListener(repository, objectMapper,
                kafkaTemplateQueResponde(), PROPS);
        String payload = """
                {"reservaId":9,"nombre":"Ana Soto","rut":"11111111-1","fecha":"2026-03-01",
                "productoId":3,"estado":"SOLICITADA"}""";

        listener.escuchar(payload);

        assertThat(repository.findAll()).hasSize(1);
        assertThat(repository.findAll().get(0).getEstado()).isEqualTo("SOLICITADA");
        assertThat(repository.findAll().get(0).getReservaId()).isEqualTo(9L);
    }

    @Test
    void guardaUnCambioDeEstadoConNombreNulo() {
        AuditoriaEventosListener listener = new AuditoriaEventosListener(repository, objectMapper,
                kafkaTemplateQueResponde(), PROPS);
        String payload = """
                {"reservaId":9,"nombre":null,"rut":null,"fecha":null,
                "productoId":3,"estado":"DEVUELTA"}""";

        listener.escuchar(payload);

        assertThat(repository.findAll()).hasSize(1);
        assertThat(repository.findAll().get(0).getNombre()).isNull();
    }

    @Test
    void payloadInvalidoNoEsRecuperable() {
        AuditoriaEventosListener listener = new AuditoriaEventosListener(repository, objectMapper,
                kafkaTemplateQueResponde(), PROPS);

        assertThatThrownBy(() -> listener.escuchar("{incompleto"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
