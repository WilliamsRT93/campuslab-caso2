package cl.duoc.campuslab.reservas.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Nombres de exchange/colas/routing-keys leidos desde application.yml
 * (prefijo campuslab.rabbitmq). La topologia real (colas, DLQ, bindings) la
 * declara ms-campuslab-rabbitmq-admin -- este microservicio solo publica,
 * no redeclara infraestructura.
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
