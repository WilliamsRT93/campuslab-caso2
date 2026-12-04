package cl.duoc.campuslab.reportes.controller;

import cl.duoc.campuslab.reportes.dto.PaginaReporteReserva;
import cl.duoc.campuslab.reportes.repository.ReporteReservaRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Panel de reservas en tiempo real, alimentado SOLO por ReservasEventosListener -- esta API nunca
 * escribe en la coleccion, solo la lee para mostrarla. Paginado por cursor ("before"): el front
 * carga las primeras 50 y, mientras el usuario hace scroll, pide paginas de 50 filas mas
 * antiguas hasta llegar al "total" (scroll infinito). El registro de auditoria vive en su
 * propio microservicio (ms-campuslab-auditoria) -- cada dominio, su propio consumidor.
 */
@RestController
@RequestMapping("/api/reportes")
public class ReportesController {

    private final ReporteReservaRepository reporteReservaRepository;

    public ReportesController(ReporteReservaRepository reporteReservaRepository) {
        this.reporteReservaRepository = reporteReservaRepository;
    }

    @GetMapping("/reservas")
    public ResponseEntity<PaginaReporteReserva> panelDeReservas(@RequestParam(required = false) Long before) {
        var items = before == null
                ? reporteReservaRepository.findTop50ByOrderByIdDesc()
                : reporteReservaRepository.findTop50ByIdLessThanOrderByIdDesc(before);
        return ResponseEntity.ok(new PaginaReporteReserva(reporteReservaRepository.count(), items));
    }
}
