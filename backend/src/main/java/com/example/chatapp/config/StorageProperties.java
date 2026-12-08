package com.example.chatapp.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotNull;

@Validated 
@ConfigurationProperties (prefix = "app.storage")
public record StorageProperties(@NotNull Path root) {
}
