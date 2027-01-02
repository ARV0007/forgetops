package com.forgetops.ai;

import com.forgetops.vector.QdrantVectorStore;
import com.forgetops.vector.VectorStore;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.nio.file.Path;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties({AiConfig.AiProperties.class, AiConfig.QdrantProperties.class,
        AiConfig.CompanyProperties.class})
public class AiConfig {

    @ConfigurationProperties(prefix = "forgetops.ai")
    public record AiProperties(String ollamaUrl, String chatModel, String shopChatModel, String embedModel, int timeoutSeconds) {
    }

    @ConfigurationProperties(prefix = "forgetops.qdrant")
    public record QdrantProperties(String url) {
    }

    @ConfigurationProperties(prefix = "forgetops.company")
    public record CompanyProperties(String tracesFile, int retrievalK) {
    }

    /** The model ForgetOps itself uses: to judge, to read a request, to attack. */
    @Bean
    @Primary
    OllamaClient ollamaClient(AiProperties props) {
        return new OllamaClient(props.ollamaUrl(), props.chatModel(), props.embedModel(),
                Duration.ofSeconds(props.timeoutSeconds()));
    }

    /** The model the company's own AI runs on. Another one than ours, if the company says so. */
    @Bean
    ChatModel shopChatModel(AiProperties props) {
        String model = props.shopChatModel() == null || props.shopChatModel().isBlank() ? props.chatModel() : props.shopChatModel();
        return new OllamaClient(props.ollamaUrl(), model, props.embedModel(), Duration.ofSeconds(props.timeoutSeconds()));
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
