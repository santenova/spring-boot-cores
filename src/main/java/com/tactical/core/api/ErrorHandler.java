package com.tactical.core.api;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler(ApiException.class)
    /** Renders a deliberate failure with its own status and a readable message. */
    public ResponseEntity<Map<String, Object>> handleApi(ApiException error) {
        log.warn("{}", error.getMessage());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error.getMessage());
        body.put("status", error.getStatus());
        return ResponseEntity.status(error.getStatus()).body(body);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    /** A wrong verb is answered as 405 with the verbs the path does take, not as a 500. */
    public ResponseEntity<Map<String, Object>> handleVerb(HttpRequestMethodNotSupportedException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error.getMessage());
        body.put("status", 405);
        return ResponseEntity.status(405).body(body);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    /** A path nothing serves - a stray /favicon.ico, a mistyped static file - is a quiet 404. */
    public ResponseEntity<Map<String, Object>> handleMissing(NoResourceFoundException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "No resource at " + error.getResourcePath());
        body.put("status", 404);
        return ResponseEntity.status(404).body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    /**
     * A body that never arrived, or one that could not be read as the type the method declares,
     * is the caller's mistake and not a fault of the service: it answers 400 in the same envelope
     * the rest of the API uses, and it is logged as a warning rather than as an unhandled error.
     * Without this the piped upload (POST /api/ingest/file with no body) reached the catch-all and
     * came back as a 500 with a stack trace.
     */
    public ResponseEntity<Map<String, Object>> handleBody(HttpMessageNotReadableException error) {
        String detail = String.valueOf(error.getMessage());
        String message = detail.contains("Required request body is missing")
                ? "A request body is required: post the content as the body, or upload it as a form field"
                : "The request body could not be read: check its syntax and the content type sent";
        log.warn("{}", message);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("status", 400);
        return ResponseEntity.status(400).body(body);
    }

    @ExceptionHandler(Exception.class)
    /** Catches anything unexpected, logs it, and answers 500 instead of a stack trace. */
    public ResponseEntity<Map<String, Object>> handleOther(Exception error) {
        log.error("Unhandled error", error);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", String.valueOf(error.getMessage()));
        body.put("status", 500);
        return ResponseEntity.status(500).body(body);
    }
}
