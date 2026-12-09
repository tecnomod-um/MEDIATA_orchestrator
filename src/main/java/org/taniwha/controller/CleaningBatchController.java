package org.taniwha.controller;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.taniwha.dto.CleaningBatchDTO.*;
import org.taniwha.service.CleaningBatchService;

@RestController
@RequestMapping("/api/cleaning/batches")
public class CleaningBatchController {
    private final CleaningBatchService cleaning;
    public CleaningBatchController(CleaningBatchService cleaning) { this.cleaning=cleaning; }
    @PostMapping public ResponseEntity<View> start(Authentication caller,@RequestHeader("Authorization") String token,@RequestBody Start request) throws Exception {
        if(!token.startsWith("Bearer ") || token.length()<=7) throw new org.springframework.web.server.ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return ResponseEntity.accepted().body(cleaning.start(caller,token.substring(7),request));
    }
    @GetMapping("/{id}") public View status(Authentication caller,@PathVariable String id) { return cleaning.status(caller,id); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<java.util.Map<String,String>> invalid(IllegalArgumentException failure) {
        return ResponseEntity.unprocessableEntity().body(java.util.Map.of("message","Invalid cleaning selection or dataset version."));
    }
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<java.util.Map<String,String>> statusFailure(org.springframework.web.server.ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(java.util.Map.of("message","Cleaning request could not be accepted or found."));
    }
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<java.util.Map<String,String>> malformed(Exception failure) {
        return ResponseEntity.badRequest().body(java.util.Map.of("message","Invalid cleaning request payload."));
    }
}
