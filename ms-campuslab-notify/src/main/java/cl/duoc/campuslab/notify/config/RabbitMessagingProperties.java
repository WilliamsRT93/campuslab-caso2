package cl.duoc.campuslab.notify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Nombres de exchange/colas/routing-keys leidos desde application.yml (prefijo campuslab.rabbitmq).
 * La topologia real (colas, DLQ, bindings) la declara ms-campuslab-rabbitmq-admin -- este
 * microservicio SOLO consume, nunca publica los mismos eventos que recibe (regla de diseno:
 * productor y consumidor nunca son el mismo servicio). Unico consumidor de las 3 colas de
 * negocio (email, prep, voucher), todas publicadas por ms-campuslab-reservas.
 */
@ConfigurationProperties(prefix = "campuslab.rabbitmq")
public record RabbitMessagingProperties(
        String exchange,
        String queueEmail,
        String queuePrep,
        String queueVoucher,
        String routingKeyEmail,
        String routingKeyPrep,
        String routingKeyVoucher) {
}
