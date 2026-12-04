package cl.duoc.campuslab.auditoria.dto;

/**
 * Espejo del DTO que publica ms-campuslab-reservas en el topico campuslab.reservas.
 * Los microservicios son independientes (sin libreria compartida): el contrato es el
 * nombre/tipo de estos campos en el JSON, no la clase Java.
 */
public record ReservaEventoDto(
        Long reservaId,
        String nombre,
        String rut,
        String fecha,
        Long productoId,
        String estado) {
}
