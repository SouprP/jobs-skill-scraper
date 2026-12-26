package com.souprpk.skillscraper;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Entry point for the Skill Scraper Spring Boot backend.
 */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class SkillScraperApplication {

    /**
     * Boots the application and locates {@code compose.yaml} whether launched from the
     * repository root (e.g. IntelliJ) or from {@code backend/}.
     *
     * @param args CLI arguments forwarded to Spring Boot
     */
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(SkillScraperApplication.class);
        // point spring docker compose to the parent folder when running with backend/ as working dir
        if (!Files.exists(Path.of("compose.yaml")) && Files.exists(Path.of("../compose.yaml"))) {
            app.setDefaultProperties(Map.of("spring.docker.compose.file", "../compose.yaml"));
        }
        app.run(args);
    }

}
