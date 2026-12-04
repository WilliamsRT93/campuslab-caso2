package cl.duoc.campuslab.reportes.repository;

import cl.duoc.campuslab.reportes.domain.ReporteReserva;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReporteReservaRepository extends JpaRepository<ReporteReserva, Long> {

    /** Primera pagina: las 50 reservas mas recientes. */
    List<ReporteReserva> findTop50ByOrderByIdDesc();

    /** Paginas siguientes del scroll infinito: las 50 reservas mas recientes ANTERIORES al cursor. */
    List<ReporteReserva> findTop50ByIdLessThanOrderByIdDesc(Long id);
}
