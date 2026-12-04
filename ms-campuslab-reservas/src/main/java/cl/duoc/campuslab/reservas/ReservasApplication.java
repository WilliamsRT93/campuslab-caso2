package cl.duoc.campuslab.reservas;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Microservicio de reservas de CampusLab.
 * Expone el CRUD de reservas y el cambio de estado del ciclo de vida.
 * Es un servicio interno: solo lo consume el BFF.
 */
@SpringBootApplication
public class ReservasApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReservasApplication.class, args);
    }
}
