package cl.duoc.campuslab.rabbitadmin.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Nombres de colas, exchanges, DLX y routing/patterns, leidos desde application.yml
 * (prefijo campuslab.rabbitmq). Ningun nombre va escrito a mano en el codigo de negocio.
 *
 * Las 3 colas de negocio (email, prep, voucher) reciben mensajes por DOS exchanges a la vez:
 * {@code exchange} (direct, routing key exacta) y {@code topicExchange} (topic, patron) --
 * asi se demuestran ambos tipos de exchange sobre las mismas colas reales.
 */
@ConfigurationProperties(prefix = "campuslab.rabbitmq")
public record RabbitMQProperties(
        String exchange,
        String topicExchange,
        String dlx,
        Map<String, String> queues,
        String dlqSuffix,
        Map<String, String> routingKeys,
        Map<String, String> topicPatterns,
        long messageTtlMs) {

    public String dlqNameFor(String logicalQueueKey) {
        return queues.get(logicalQueueKey) + dlqSuffix;
    }
}
