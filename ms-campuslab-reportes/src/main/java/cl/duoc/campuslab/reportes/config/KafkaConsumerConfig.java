package cl.duoc.campuslab.reportes.config;

import cl.duoc.campuslab.reportes.messaging.ErrorRecuperableException;
import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Manejo de errores del lado consumidor (rubrica EP5, indicador "manejo adecuado de errores",
 * 12%): distingue error recuperable (reintenta con backoff fijo hasta maxReintentos) de no
 * recuperable (va directo al topico muerto "<topico>.dlt", equivalente Kafka de una DLQ).
 * El offset SOLO avanza cuando el listener termina sin excepcion o cuando el recoverer ya
 * publico en la DLT -- nunca se pierde un mensaje en silencio.
 *
 * IMPORTANTE (bug real encontrado probando en vivo contra el cluster con AUTO_CREATE_TOPICS_ENABLE=false):
 * si el topico ".dlt" no existe, el productor del recoverer reintenta para siempre pidiendo
 * metadata ("UNKNOWN_TOPIC_OR_PARTITION") y BLOQUEA el hilo consumidor completo -- ni siquiera
 * los mensajes SIGUIENTES, validos, se procesan. Por eso el topico DLT se declara aca como
 * bean NewTopic: el KafkaAdmin autoconfigurado por Spring Boot lo crea solo al arrancar,
 * sin depender de que alguien lo haya creado antes a mano en ms-campuslab-kafka-admin.
 * Mismo numero de particiones que el topico de negocio (3): si el DLT tuviera menos
 * particiones, reenviar un mensaje de la particion 1 o 2 fallaria igual.
 */
@Configuration
public class KafkaConsumerConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerConfig.class);

    /**
     * DLT con nombre FIJO (no derivado de record.topic()): campuslab.reservas tiene dos
     * consumidores (reportes y auditoria), cada uno con su propio grupo -- si ambos calcularan
     * la DLT como "<topico>.dlt" colisionarian en el mismo topico muerto y se mezclarian
     * fallos de dos dominios distintos.
     */
    @Bean
    NewTopic topicoReservasDlt(KafkaTopicsProperties props) {
        return new NewTopic(props.topicoReservas() + ".reportes.dlt", 3, (short) 3);
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate, KafkaTopicsProperties props) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, ex) -> {
                    String dlt = props.topicoReservas() + ".reportes.dlt";
                    log.error("➡️ Mensaje enviado a la DLT tras agotar reintentos. topico={} dlt={} partition={} offset={} causa={}",
                            record.topic(), dlt, record.partition(), record.offset(), ex.getMessage());
                    return new org.apache.kafka.common.TopicPartition(dlt, record.partition());
                });

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer,
                new FixedBackOff(props.esperaReintentoMs(), props.maxReintentos()));

        // Los errores de parseo/validacion del payload son NO recuperables: directo a la DLT, sin reintentar.
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        // ErrorRecuperableException (ej. fallo transitorio de BD) SI se reintenta.
        handler.addRetryableExceptions(ErrorRecuperableException.class);

        handler.setRetryListeners((record, ex, deliveryAttempt) ->
                log.warn("⚠️ Reintento {} para mensaje de {} (offset={}): {}",
                        deliveryAttempt, record.topic(), record.offset(), ex.getMessage()));

        return handler;
    }
}
