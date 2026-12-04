package cl.duoc.campuslab.reservas.dto;

/**
 * Evento tipado que se publica en el topico Kafka campuslab.reservas. Espejo del DTO que
 * espera ms-campuslab-reporteria (microservicios independientes, sin libreria compartida: el
 * contrato es el nombre/tipo de estos campos en el JSON, no la clase Java).
 */
public record ReservaEventoDto(
        Long reservaId,
        String nombre,
        String rut,
        String fecha,
        Long productoId,
        String estado) {
}
