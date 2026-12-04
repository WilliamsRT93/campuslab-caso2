package cl.duoc.campuslab.auditoria.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;

/**
 * Fila del registro de auditoria: una por cada cambio de estado en el ciclo de vida de una
 * reserva (quien la solicito, cuando fue aprobada, preparada, usada, devuelta o cancelada).
 */
@Entity
public class EventoAuditoria {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long reservaId;
    private String nombre;
    private String rut;
    private String fecha;
    private Long productoId;
    private String estado;
    private Instant registradoEn;

    protected EventoAuditoria() {
    }

    public EventoAuditoria(Long reservaId, String nombre, String rut, String fecha, Long productoId, String estado) {
        this.reservaId = reservaId;
        this.nombre = nombre;
        this.rut = rut;
        this.fecha = fecha;
        this.productoId = productoId;
        this.estado = estado;
        this.registradoEn = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getReservaId() {
        return reservaId;
    }

    public String getNombre() {
        return nombre;
    }

    public String getRut() {
        return rut;
    }

    public String getFecha() {
        return fecha;
    }

    public Long getProductoId() {
        return productoId;
    }

    public String getEstado() {
        return estado;
    }

    public Instant getRegistradoEn() {
        return registradoEn;
    }
}
