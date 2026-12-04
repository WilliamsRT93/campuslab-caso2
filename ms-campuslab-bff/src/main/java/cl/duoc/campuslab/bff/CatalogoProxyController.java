package cl.duoc.campuslab.bff;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Enruta todas las llamadas /api/catalogo/** hacia el microservicio de catalogo. */
@RestController
public class CatalogoProxyController {

    private final ForwardService forward;
    private final String catalogoUrl;

    public CatalogoProxyController(ForwardService forward,
                                  @Value("${campuslab.downstream.catalogo-url}") String catalogoUrl) {
        this.forward = forward;
        this.catalogoUrl = catalogoUrl;
    }

    @RequestMapping("/api/catalogo/**")
    public ResponseEntity<String> proxy(HttpServletRequest request,
                                        @RequestBody(required = false) String body) {
        String query = request.getQueryString();
        String url = catalogoUrl + request.getRequestURI() + (query != null ? "?" + query : "");
        MediaType contentType = request.getContentType() != null
                ? MediaType.parseMediaType(request.getContentType()) : null;
        return forward.forward(HttpMethod.valueOf(request.getMethod()), url, body, contentType);
    }
}
