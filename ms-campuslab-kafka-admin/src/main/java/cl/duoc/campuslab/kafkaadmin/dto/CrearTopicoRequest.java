package cl.duoc.campuslab.kafkaadmin.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * DTO con validacion para evitar topicos con nombres vacios o configuraciones invalidas
 * (rubrica EP5: validacion de parametros de entrada). Las anotaciones @Schema son solo
 * para que Swagger muestre la descripcion y un valor de ejemplo de cada campo en el
 * formulario de "Try it out" -- no cambian la validacion (eso lo hacen @NotBlank/@Pattern/@Min/@Max).
 */
public record CrearTopicoRequest(

        @Schema(description = "Nombre del topico. Convencion del proyecto: '<dominio>.<entidad>', ej. campuslab.ventas",
                example = "campuslab.ventas")
        @NotBlank(message = "El nombre del topico no puede estar vacio")
        @Pattern(regexp = "^[a-zA-Z0-9._-]{3,249}$",
                message = "El nombre debe tener 3-249 caracteres (letras, numeros, puntos, guiones y guion bajo)")
        String nombre,

        @Schema(description = "Numero de particiones: a mas particiones, mas paralelismo (varios consumidores del "
                + "mismo grupo pueden leer particiones distintas al mismo tiempo). 3 es un buen valor por defecto "
                + "para este proyecto (2 brokers, poca carga).", example = "3")
        @Min(value = 1, message = "Debe haber al menos 1 particion")
        @Max(value = 50, message = "Maximo 50 particiones")
        int particiones,

        @Schema(description = "En cuantos brokers se replica cada particion (tolerancia a fallos). No puede ser "
                + "mayor a la cantidad de brokers del cluster -- en este proyecto hay 2 brokers, asi que el maximo "
                + "util es 2.", example = "2")
        @Min(value = 1, message = "El factor de replicacion debe ser al menos 1")
        @Max(value = 10, message = "Factor de replicacion maximo 10")
        short factorReplicacion,

        @Schema(description = "Cuanto tiempo (en milisegundos) Kafka conserva los mensajes antes de poder borrarlos. "
                + "Opcional: si se omite, el topico hereda el valor por defecto del broker (168 horas). "
                + "604800000 ms = 7 dias.", example = "604800000")
        Long retencionMs,

        @Schema(description = "Que hace Kafka con los mensajes viejos: 'delete' los borra al cumplirse retencionMs "
                + "(uso normal de este proyecto); 'compact' en vez de borrar conserva solo el ULTIMO mensaje por "
                + "key (util para topicos tipo 'estado actual', no se usa en este proyecto). Opcional.",
                example = "delete")
        @Pattern(regexp = "delete|compact", message = "cleanupPolicy debe ser 'delete' o 'compact'")
        String cleanupPolicy) {
}
