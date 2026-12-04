package cl.duoc.campuslab.rabbitadmin.config;

import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologia completa de mensajeria del caso CampusLab: 1 exchange direct (cmd.direct) + 1
 * exchange topic (cmd.topic) + 1 DLX (cmd.dead.dlx), y 3 colas de negocio -- q.cmd.email
 * (avisar al estudiante), q.cmd.prep (ticket de preparacion para el tecnico) y q.cmd.voucher
 * (comprobante de reserva aprobada/devuelta) -- cada una con su propia DLQ y bindings a AMBOS
 * exchanges (direct por routing key exacta, topic por patron).
 *
 * Esta clase SOLO declara infraestructura de mensajeria -- no contiene logica de negocio
 * (el codigo no mezcla logica de negocio con configuracion de mensajeria).
 */
@Configuration
public class RabbitMQTopologyConfig {

    private static final Logger log = LoggerFactory.getLogger(RabbitMQTopologyConfig.class);

    private final RabbitMQProperties props;

    public RabbitMQTopologyConfig(RabbitMQProperties props) {
        this.props = props;
    }

    @Bean
    public RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
        RabbitAdmin admin = new RabbitAdmin(connectionFactory);
        admin.setAutoStartup(true);
        return admin;
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        template.setConfirmCallback((correlation, ack, cause) -> log.info(
                "Publisher confirm {} -> {}", ack ? "ACK" : "NACK", correlation != null ? correlation.getId() : "sin-id"));
        template.setReturnsCallback(returned -> log.warn(
                "Mensaje devuelto (sin cola destino): exchange={} routingKey={}", returned.getExchange(), returned.getRoutingKey()));
        return template;
    }

    @Bean
    public DirectExchange cmdDirectExchange() {
        return new DirectExchange(props.exchange(), true, false);
    }

    @Bean
    public TopicExchange cmdTopicExchange() {
        return new TopicExchange(props.topicExchange(), true, false);
    }

    @Bean
    public DirectExchange cmdDeadLetterExchange() {
        return new DirectExchange(props.dlx(), true, false);
    }

    // --- q.cmd.email ---

    @Bean
    public Queue emailQueue() {
        return buildQueueWithDlq("email");
    }

    @Bean
    public Queue emailDlq() {
        return QueueBuilder.durable(props.dlqNameFor("email")).build();
    }

    @Bean
    public Binding emailDirectBinding() {
        return BindingBuilder.bind(emailQueue()).to(cmdDirectExchange()).with(props.routingKeys().get("email"));
    }

    @Bean
    public Binding emailTopicBinding() {
        return BindingBuilder.bind(emailQueue()).to(cmdTopicExchange()).with(props.topicPatterns().get("email"));
    }

    @Bean
    public Binding emailDlqBinding() {
        return BindingBuilder.bind(emailDlq()).to(cmdDeadLetterExchange()).with(props.queues().get("email"));
    }

    // --- q.cmd.prep ---

    @Bean
    public Queue prepQueue() {
        return buildQueueWithDlq("prep");
    }

    @Bean
    public Queue prepDlq() {
        return QueueBuilder.durable(props.dlqNameFor("prep")).build();
    }

    @Bean
    public Binding prepDirectBinding() {
        return BindingBuilder.bind(prepQueue()).to(cmdDirectExchange()).with(props.routingKeys().get("prep"));
    }

    @Bean
    public Binding prepTopicBinding() {
        return BindingBuilder.bind(prepQueue()).to(cmdTopicExchange()).with(props.topicPatterns().get("prep"));
    }

    @Bean
    public Binding prepDlqBinding() {
        return BindingBuilder.bind(prepDlq()).to(cmdDeadLetterExchange()).with(props.queues().get("prep"));
    }

    // --- q.cmd.voucher ---

    @Bean
    public Queue voucherQueue() {
        return buildQueueWithDlq("voucher");
    }

    @Bean
    public Queue voucherDlq() {
        return QueueBuilder.durable(props.dlqNameFor("voucher")).build();
    }

    @Bean
    public Binding voucherDirectBinding() {
        return BindingBuilder.bind(voucherQueue()).to(cmdDirectExchange()).with(props.routingKeys().get("voucher"));
    }

    @Bean
    public Binding voucherTopicBinding() {
        return BindingBuilder.bind(voucherQueue()).to(cmdTopicExchange()).with(props.topicPatterns().get("voucher"));
    }

    @Bean
    public Binding voucherDlqBinding() {
        return BindingBuilder.bind(voucherDlq()).to(cmdDeadLetterExchange()).with(props.queues().get("voucher"));
    }

    /**
     * Cola de negocio durable con argumentos de dead-lettering apuntando al DLX, usando el
     * NOMBRE de la cola como routing key de la DLQ (patron 1 cola -> 1 DLQ; funciona igual para
     * mensajes muertos llegados por el binding direct o por el binding topic). Los mensajes que
     * esperan mas de messageTtlMs sin ser consumidos expiran y viajan a la DLQ (reason=expired).
     */
    private Queue buildQueueWithDlq(String logicalKey) {
        String nombre = props.queues().get(logicalKey);
        Map<String, Object> args = new HashMap<>();
        args.put("x-dead-letter-exchange", props.dlx());
        args.put("x-dead-letter-routing-key", nombre);
        args.put("x-message-ttl", props.messageTtlMs());
        return QueueBuilder.durable(nombre).withArguments(args).build();
    }
}
