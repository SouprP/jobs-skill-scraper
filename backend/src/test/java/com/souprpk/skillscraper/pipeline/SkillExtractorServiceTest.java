package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SkillExtractorServiceTest {

    @Mock
    private RuntimeConfigService runtimeConfigService;

    private HttpServer server;
    private String baseUrl;
    private SkillExtractorService extractorService;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

        extractorService = new SkillExtractorService(new SkillCatalog(), runtimeConfigService, JsonMapper.builder().build());
    }

    @AfterEach
    void tearDown() {
        extractorService.shutdown();
        server.stop(0);
    }

    @Test
    void aiModeCallsOpenAiCompatibleEndpointWithOptionalBearerKeyAndNormalizesSkills() {
        java.util.concurrent.atomic.AtomicReference<String> seenAuth = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/v1/chat/completions", exchange -> {
            seenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String responseJson = """
                    {
                      "choices": [
                        {
                          "message": {
                            "content": "```json\\n[\\"Java\\", \\"K8s\\", \\"Quarkus\\", \\"Spring Boot\\"]\\n```"
                          }
                        }
                      ]
                    }
                    """;
            byte[] bytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .extractorMode(ExtractorMode.AI)
                .allowUnknownSkillTags(true)
                .aiBaseUrl(baseUrl)
                .aiModel("docker.io/ai/qwen2.5:7B-Q4_0")
                .aiApiKey("sk-test-key")
                .aiTimeoutMs(5000L)
                .build());

        Set<String> skills = extractorService.extractAndNormalize(
                "Junior Java Engineer",
                "Build cloud services",
                List.of("Postgres")
        );

        assertThat(seenAuth.get()).isEqualTo("Bearer sk-test-key");
        assertThat(skills).containsExactlyInAnyOrder(
                "postgresql", "java", "kubernetes", "quarkus", "spring_boot"
        );
    }

    @Test
    void aiModeFallsBackToRegexWhenLocalModelIsUnavailable() {
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });

        when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .extractorMode(ExtractorMode.AI)
                .aiBaseUrl(baseUrl)
                .aiModel("ai/llama3.2")
                .aiTimeoutMs(3000L)
                .build());

        Set<String> skills = extractorService.extractAndNormalize(
                "Junior Java Developer",
                "Experience with Spring Boot and Docker required.",
                List.of()
        );

        assertThat(skills).containsExactlyInAnyOrder("java", "spring_boot", "docker");
    }
}
