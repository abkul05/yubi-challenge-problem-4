package com.vachan.auditor.api;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Serves the compiled React SPA console at {@code /} with permanent redirects on legacy shell paths. */
@Controller
public class UiController {
    @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<byte[]> index() throws IOException {
        ClassPathResource res = new ClassPathResource("static/dashboard.html");
        if (!res.exists()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("React frontend bundle not built; run `make ui`.".getBytes());
        }
        try (InputStream in = res.getInputStream()) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate")
                    .contentType(MediaType.TEXT_HTML)
                    .body(in.readAllBytes());
        }
    }

    @GetMapping({"/ui", "/ui/", "/dashboard", "/dashboard.html"})
    public ResponseEntity<Void> redirectLegacyUi() {
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(URI.create("/"));
        return new ResponseEntity<>(headers, HttpStatus.PERMANENT_REDIRECT);
    }
}
