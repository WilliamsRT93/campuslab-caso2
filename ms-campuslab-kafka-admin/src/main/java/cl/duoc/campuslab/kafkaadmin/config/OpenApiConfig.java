package cl.duoc.campuslab.kafkaadmin.config;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Habilita el boton "Authorize" (candado) de Swagger-UI para pegar el JWT de Cognito y que el
 * "Try it out" de cada endpoint ya lo mande como header Authorization -- sin esto Swagger no
 * ofrece forma de autenticar las llamadas (a diferencia de ms-campuslab-rabbitmq-admin, que tiene
 * su propio boton "Obtener token" en static/swagger.html). El JWT se consigue iniciando sesion
 * como admin/Admin123! (ver guia rapida de Swagger) o con el boton de RabbitMQ admin en :8083.
 */
@Configuration
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT",
        description = "Pegar el JWT de Cognito (solo el token, sin la palabra 'Bearer').")
public class OpenApiConfig {

    @Bean
    public OpenApiCustomizer seguridadGlobal() {
        return openApi -> openApi.addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
