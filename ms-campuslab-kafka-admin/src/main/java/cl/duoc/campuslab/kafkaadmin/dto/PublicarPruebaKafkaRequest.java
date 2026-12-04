package cl.duoc.campuslab.kafkaadmin.dto;

import jakarta.validation.constraints.Pattern;

/**
 * Caso de prueba prefabricado: publica un evento de RESERVA valido o deliberadamente malformado
 * en campuslab.reservas, para demostrar en el panel de Swagger el flujo completo Kafka ->
 * ms-campuslab-reportes / ms-campuslab-auditoria (incluyendo el camino de error -> DLT). Un
 * solo mensaje alimenta a la vez ambos paneles, porque ambos consumen el mismo topico.
 * "casosPrefabricados()" en el controller expone los 2 casos listos para usar desde el boton
 * "Try it out" de Swagger.
 */
public record PublicarPruebaKafkaRequest(

        @Pattern(regexp = "VALIDO|MALFORMADO", message = "tipoCaso debe ser 'VALIDO' o 'MALFORMADO'")
        String tipoCaso) {
}
