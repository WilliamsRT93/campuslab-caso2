package cl.duoc.campuslab.catalogo;

import org.springframework.data.jpa.repository.JpaRepository;

/** Repositorio JPA del catalogo de productos. */
public interface ProductoRepository extends JpaRepository<Producto, Long> {
}
