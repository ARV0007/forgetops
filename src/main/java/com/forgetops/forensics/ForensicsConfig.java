package com.forgetops.forensics;

import com.forgetops.ai.EmbeddingModel;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Configuration
@EnableConfigurationProperties(ForensicsConfig.ForensicsProperties.class)
public class ForensicsConfig {

    /** Raw disk copies to attack live under this folder (one sub-folder per piece of evidence). */
    @ConfigurationProperties(prefix = "forgetops.forensics")
    public record ForensicsProperties(String evidenceDir) {
    }

    @Bean
    GhostScanner ghostScanner(ForensicsProperties props, EmbeddingModel embedder) {
        return new GhostScanner(Path.of(props.evidenceDir()), embedder);
    }
}
