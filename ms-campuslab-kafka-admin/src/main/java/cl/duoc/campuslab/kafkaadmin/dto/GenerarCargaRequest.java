package cl.duoc.campuslab.kafkaadmin.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

/**
 * Prueba de carga configurable: publica en burst "cantidadMensajes" eventos de reserva en
 * campuslab.reservas para forzar consumer lag visible mientras ms-campuslab-reportes y
 * ms-campuslab-auditoria los procesan. "tipoCaso" elige la mezcla: VALIDO (todos validos),
 * MALFORMADO (todos deliberadamente invalidos -> terminan en el topico .dlt de cada
 * consumidor) o MIXTO (alterna uno y uno, mitad/mitad). El tope de 2000 evita que el boton
 * del frontend sature el cluster de demostracion.
 */
public record GenerarCargaRequest(

        @Min(value = 1, message = "cantidadMensajes debe ser al menos 1")
        @Max(value = 2000, message = "cantidadMensajes no puede superar 2000")
        int cantidadMensajes,

        @Pattern(regexp = "VALIDO|MALFORMADO|MIXTO", message = "tipoCaso debe ser 'VALIDO', 'MALFORMADO' o 'MIXTO'")
        String tipoCaso) {
}
