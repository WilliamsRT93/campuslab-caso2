package cl.duoc.campuslab.reportes.dto;

import cl.duoc.campuslab.reportes.domain.ReporteReserva;
import java.util.List;

/**
 * Pagina de reservas para scroll infinito: "total" es el conteo real de filas en la base (para
 * que el front sepa cuantas le faltan por cargar), "items" son las 50 siguientes mas antiguas
 * que el cursor "before" (o las 50 mas recientes si no se envia cursor).
 */
public record PaginaReporteReserva(long total, List<ReporteReserva> items) {
}
