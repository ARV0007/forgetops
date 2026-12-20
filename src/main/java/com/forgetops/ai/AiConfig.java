package com.forgetops.ai;

import com.forgetops.vector.QdrantVectorStore;
import com.forgetops.vector.VectorStore;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties({AiConfig.AiProperties.class, AiConfig.QdrantProperties.class,
        AiConfig.CompanyProperties.class})
public class AiConfig {

    @ConfigurationProperties(prefix = "forgetops.ai")
    public record AiProperties(String ollamaUrl, String chatModel, String embedModel, int timeoutSeconds) {
    }

    @ConfigurationProperties(prefix = "forgetops.qdrant")
    public record QdrantProperties(String url) {
    }

    @ConfigurationProperties(prefix = "forgetops.company")
    public record CompanyProperties(String tracesFile, int retrievalK) {
    }

    @Bean
    OllamaClient ollamaClient(AiProperties props) {
        return new OllamaClient(props.ollamaUrl(), props.chatModel(), props.embedModel(),
                Duration.ofSeconds(props.timeoutSeconds()));
    }

    @Bean
    VectorStore vectorStore(QdrantProperties props) {
        return new QdrantVectorStore(props.url());
    }

    @Bean
    TraceLog traceLog(CompanyProperties props) {
        return new TraceLog(Path.of(props.tracesFile()));
    }
}
