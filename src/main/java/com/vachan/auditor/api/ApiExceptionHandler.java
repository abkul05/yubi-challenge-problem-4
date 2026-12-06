package com.vachan.auditor.api;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.vachan.auditor.engine.AuditEngine.DuplicateSessionException;
import com.vachan.auditor.engine.AuditEngine.TooManySessionsException;
import com.vachan.auditor.service.AuditorService.SessionHaltedConflictException;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain & validation errors to FastAPI-compatible {@code {"detail": "..."}} payloads. */
@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("detail", safeMsg(ex.getMessage(), "Not found")));
    }

    @ExceptionHandler({DuplicateSessionException.class, SessionHaltedConflictException.class})
    public ResponseEntity<Map<String, String>> conflict(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("detail", safeMsg(ex.getMessage(), "Conflict")));
    }

    @ExceptionHandler(TooManySessionsException.class)
    public ResponseEntity<Map<String, String>> tooMany(TooManySessionsException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(Map.of("detail", safeMsg(ex.getMessage(), "Too many open sessions")));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Map<String, String>> unprocessable(Exception ex) {
        String msg = ex.getMessage();
        if (ex instanceof HttpMessageNotReadableException && ex.getCause() instanceof JsonMappingException jme) {
            msg = jme.getOriginalMessage();
        }
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of("detail", safeMsg(msg, "Invalid request payload")));
    }

    private static String safeMsg(String m, String fallback) {
        return (m == null || m.isBlank()) ? fallback : m;
    }
}
