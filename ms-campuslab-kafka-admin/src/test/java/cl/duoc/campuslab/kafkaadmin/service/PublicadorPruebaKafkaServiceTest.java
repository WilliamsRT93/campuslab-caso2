package cl.duoc.campuslab.kafkaadmin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cl.duoc.campuslab.kafkaadmin.config.KafkaAdminProperties;
import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.GenerarCargaResponse;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaRequest;
import cl.duoc.campuslab.kafkaadmin.dto.PublicarPruebaKafkaResponse;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/** Verifica que el caso VALIDO publique JSON parseable y el MALFORMADO publique JSON roto a proposito. */
class PublicadorPruebaKafkaServiceTest {

    private static final KafkaAdminProperties PROPS = new KafkaAdminProperties(
            Map.of("reservas", new KafkaAdminProperties.TopicoConfig("campuslab.reservas", 3, 3, 2592000000L, "delete")),
            "reservas",
            ".dlt");

    @SuppressWarnings("unchecked")
    private KafkaTemplate<String, String> kafkaTemplateQueResponde(String topico) {
        KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
        SendResult<String, String> sendResult = new SendResult<>(
                new ProducerRecord<>(topico, "k", "v"),
                new RecordMetadata(new TopicPartition(topico, 0), 0, 0, 0, 0, 0));
        when(kafkaTemplate.send(eq(topico), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(sendResult));
        return kafkaTemplate;
    }

    @Test
    void publicaUnaReservaValidaConJsonParseable() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        PublicarPruebaKafkaResponse respuesta = service.publicar(new PublicarPruebaKafkaRequest("VALIDO"));

        assertThat(respuesta.topico()).isEqualTo("campuslab.reservas");
        assertThat(respuesta.payloadEnviado()).contains("\"reservaId\"").contains("\"estado\": \"SOLICITADA\"");
    }

    @Test
    void publicaUnaReservaMalformadaQueNoEsJsonValido() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        PublicarPruebaKafkaResponse respuesta = service.publicar(new PublicarPruebaKafkaRequest("MALFORMADO"));

        assertThat(respuesta.topico()).isEqualTo("campuslab.reservas");
        // JSON a proposito sin cerrar: new com.fasterxml.jackson.databind.ObjectMapper().readTree(...) debe fallar.
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () ->
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(respuesta.payloadEnviado()));
        assertThat(respuesta.detalle()).contains(".dlt");
    }

    @Test
    void enviaAlTopicoPublicadoPorLaPropiedadDeConfiguracion() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        service.publicar(new PublicarPruebaKafkaRequest("VALIDO"));

        org.mockito.Mockito.verify(kafkaTemplate).send(eq("campuslab.reservas"), any(), argThat((String p) -> p.contains("reservaId")));
    }

    @Test
    void generaCargaSoloValidaPublicandoLaCantidadDeMensajesPedida() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        GenerarCargaResponse respuesta = service.generarCarga(new GenerarCargaRequest(10, "VALIDO"));

        assertThat(respuesta.topico()).isEqualTo("campuslab.reservas");
        assertThat(respuesta.mensajesPublicados()).isEqualTo(10);
        assertThat(respuesta.validos()).isEqualTo(10);
        assertThat(respuesta.malformados()).isEqualTo(0);
        org.mockito.Mockito.verify(kafkaTemplate, org.mockito.Mockito.times(10)).send(eq("campuslab.reservas"), any(), any());
    }

    @Test
    void generaCargaSoloMalformadaSinMensajesValidos() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        GenerarCargaResponse respuesta = service.generarCarga(new GenerarCargaRequest(10, "MALFORMADO"));

        assertThat(respuesta.validos()).isEqualTo(0);
        assertThat(respuesta.malformados()).isEqualTo(10);
        assertThat(respuesta.detalle()).contains(".dlt");
    }

    @Test
    void generaCargaMixtaConMitadValidosYMitadMalformados() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate, PROPS);

        GenerarCargaResponse respuesta = service.generarCarga(new GenerarCargaRequest(10, "MIXTO"));

        assertThat(respuesta.mensajesPublicados()).isEqualTo(10);
        assertThat(respuesta.validos()).isEqualTo(5);
        assertThat(respuesta.malformados()).isEqualTo(5);
    }

    @Test
    void generarCargaConTopicoDePruebaDesconocidoLanzaSolicitudInvalida() {
        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateQueResponde("campuslab.reservas");
        PublicadorPruebaKafkaService service = new PublicadorPruebaKafkaService(kafkaTemplate,
                new KafkaAdminProperties(Map.of(), "reservas", ".dlt"));

        assertThatThrownBy(() -> service.generarCarga(new GenerarCargaRequest(10, "VALIDO")))
                .isInstanceOf(cl.duoc.campuslab.kafkaadmin.exception.SolicitudInvalidaException.class);
    }
}
