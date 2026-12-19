package com.example.chatapp.config;

import java.nio.file.Files;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
class InternalHealthController {
    private final JdbcClient jdbc;
    private final StorageProperties storage;

    @GetMapping("/internal/health")
    ResponseEntity<Map<String, String>> health() {
        boolean ready;
        try {
            ready = Files.isDirectory(storage.root()) && Files.isWritable(storage.root())
                    && jdbc.sql("SELECT 1").query(Integer.class).single() == 1;
        } catch (DataAccessException unavailable) {
            ready = false;
        }
        return ResponseEntity.status(ready ? 200 : 503).cacheControl(CacheControl.noStore())
                .body(Map.of("status", ready ? "UP" : "DOWN"));
    }
}
