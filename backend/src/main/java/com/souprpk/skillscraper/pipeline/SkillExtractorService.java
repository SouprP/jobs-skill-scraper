package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Extracts and normalizes technical + soft skills using either fast deterministic {@code REGEX}
 * rules or any OpenAI-compatible {@code AI} endpoint (Docker Model Runner, Ollama, OpenAI, Gemini,
 * Claude, OpenRouter) with automatic fallback to {@code REGEX}.
 */
@Slf4j
@Service
public class SkillExtractorService {

    private static final int MAX_DESCRIPTION_CHARS = 4_000;

    private static final String SYSTEM_PROMPT = """
            You are a precise skill extractor for IT job postings (English and Polish).
            Extract concrete TECHNICAL skills and SOFT skills explicitly mentioned in the title or description:
            - Programming languages (e.g. "Java", "Kotlin", "Python", "TypeScript", "SQL", "Go", "C#")
            - Frameworks & libraries (e.g. "Spring Boot", "Hibernate", "React", "Angular", "JUnit", "Mockito", "Kafka", "RabbitMQ")
            - Databases & caches (e.g. "PostgreSQL", "MySQL", "MongoDB", "Redis", "Elasticsearch", "Oracle")
            - Cloud, DevOps & build tools (e.g. "Docker", "Kubernetes", "AWS", "Azure", "GCP", "Git", "CI/CD", "Jenkins", "GitHub Actions", "Terraform", "Linux", "Maven", "Gradle")
            - Technical protocols & methodologies (e.g. "REST API", "GraphQL", "gRPC", "Microservices", "OAuth2", "Agile", "Scrum")
            - Soft skills (e.g. "Communication", "Teamwork", "Problem Solving", "Critical Thinking", "Analytical Thinking", "Time Management", "Leadership", "Mentoring", "Adaptability", "Proactivity", "Attention to Detail", "Customer Support")

            Strict rules:
            1. Respond ONLY with a valid JSON array of short canonical skill strings in English (no markdown, no explanations). Return [] if none are found.
            2. Normalize Polish soft skill names to concise English equivalents (e.g. "praca w zespole" -> "Teamwork", "komunikatywność" -> "Communication", "rozwiązywanie problemów" -> "Problem Solving", "zarządzanie czasem" -> "Time Management").
            3. Do NOT include spoken language levels, seniority, job titles, degrees, or company perks (exclude "English B2", "Polish", "Junior", "Computer Science", "remote", "B2B", "Multisport").
            4. Strip version numbers and qualifiers: "Java 17/21" -> "Java", "basic Git" -> "Git", "PostgreSQL 16" -> "PostgreSQL".
            5. Split combined items: "Docker/Kubernetes" -> "Docker", "Kubernetes"; "HTML/CSS" -> "HTML", "CSS".
            6. Do NOT infer or invent skills that are not explicitly written in the text.

            Examples:
            Input: "Junior Java Developer — Experience with Java 21, Spring Boot, Hibernate/JPA, PostgreSQL, REST APIs, Git, Maven, and basic Docker. Strong problem solving and good communication required. English B2."
            Output: ["Java", "Spring Boot", "Hibernate", "JPA", "PostgreSQL", "REST API", "Git", "Maven", "Docker", "Problem Solving", "Communication"]

            Input: "Stażysta Backend (Python) — Znajomość Python 3, FastAPI lub Django, SQL (MySQL/PostgreSQL), Redis, Linux, GitHub Actions oraz praca w zespole i myślenie analityczne. Oferujemy pracę zdalną i kartę Multisport."
            Output: ["Python", "FastAPI", "Django", "SQL", "MySQL", "PostgreSQL", "Redis", "Linux", "GitHub Actions", "Teamwork", "Analytical Thinking"]

            Input: "Office Admin Intern — Helping with mail and desk bookings. Polish and English B2, B2B contract."
            Output: []
            """;

    private final SkillCatalog skillCatalog;
    private final RuntimeConfigService runtimeConfigService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public SkillExtractorService(
            SkillCatalog skillCatalog,
            RuntimeConfigService runtimeConfigService,
            ObjectMapper objectMapper
    ) {
        this.skillCatalog = skillCatalog;
        this.runtimeConfigService = runtimeConfigService;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @PreDestroy
    public void shutdown() {
        httpClient.close();
    }

    /**
     * Extracts and normalizes skills for a posting by combining structured job-board tags with
     * either OpenAI-compatible AI extraction or deterministic {@link SkillCatalog} regex matching.
     *
     * @param jobTitle         posting title
     * @param jobDescription   cleaned plain-text description
     * @param structuredSkills optional structured tags provided directly by the job board
     * @return deduplicated set of canonical skill IDs
     */
    public Set<String> extractAndNormalize(String jobTitle, String jobDescription, Collection<String> structuredSkills) {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        Map<String, List<String>> customRules = config.getRegexSkills();
        boolean allowUnknownTags = config.isAllowUnknownSkillTags();

        Set<String> normalized = new LinkedHashSet<>();
        if (structuredSkills != null) {
            normalized.addAll(skillCatalog.normalizeAll(structuredSkills, customRules, allowUnknownTags));
        }

        ExtractorMode mode = config.getExtractorMode() != null ? config.getExtractorMode() : ExtractorMode.REGEX;
        boolean hasDescription = jobDescription != null && !jobDescription.isBlank();
        if (mode == ExtractorMode.AI && (hasDescription || normalized.isEmpty())) {
            try {
                Set<String> llmRaw = callOpenAiCompatibleLlm(config, jobTitle, jobDescription);
                Set<String> llmNormalized = skillCatalog.normalizeAll(llmRaw, customRules, allowUnknownTags);
                if (!llmNormalized.isEmpty()) {
                    normalized.addAll(llmNormalized);
                    return normalized;
                }
                log.debug("AI extractor returned no recognized skills for [{}], falling back to regex", jobTitle);
            } catch (Exception ex) {
                // rethrow on explicit user abort so we don't silently persist via regex after queue clear
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
                log.warn("AI extractor unavailable ({}), falling back to REGEX", ex.getMessage());
            }
        }

        normalized.addAll(skillCatalog.extractFromText(jobTitle, jobDescription, customRules));
        return normalized;
    }

    /**
     * Sends the posting title and truncated description to an OpenAI-compatible {@code /chat/completions} endpoint.
     */
    private Set<String> callOpenAiCompatibleLlm(RuntimeScraperConfig config, String jobTitle, String jobDescription) {
        String baseUrl = config.getAiBaseUrl();
        String model = config.getAiModel();
        if (baseUrl == null || baseUrl.isBlank() || model == null || model.isBlank()) {
            throw new IllegalStateException("AI model baseUrl/model is not configured");
        }

        String endpoint = baseUrl.endsWith("/")
                ? baseUrl + "chat/completions"
                : baseUrl + "/chat/completions";

        String safeTitle = jobTitle != null ? jobTitle.trim() : "";
        String safeDesc = jobDescription != null ? jobDescription.trim() : "";
        if (safeDesc.length() > MAX_DESCRIPTION_CHARS) {
            safeDesc = safeDesc.substring(0, MAX_DESCRIPTION_CHARS);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("temperature", 0.0);
        payload.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", "Title: " + safeTitle + "\n\nDescription:\n" + safeDesc)
        ));

        String jsonBody = objectMapper.writeValueAsString(payload);
        long timeoutMs = config.getAiTimeoutMs();

        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));

            String apiKey = config.getAiApiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + apiKey.trim());
            }

            HttpResponse<String> response = httpClient.send(
                    reqBuilder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("LLM returned HTTP " + response.statusCode());
            }

            return parseSkillsFromChatCompletion(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for LLM response", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("LLM extraction failed: " + ex.getMessage(), ex);
        }
    }

    /**
     * Extracts the skill list from an OpenAI chat-completion JSON response, tolerating markdown fences
     * or plain comma/newline-delimited output when a small local model ignores strict JSON formatting.
     *
     * @param responseJson raw HTTP JSON response body
     * @return extracted raw skill strings before alias normalization
     */
    Set<String> parseSkillsFromChatCompletion(String responseJson) {
        JsonNode root = objectMapper.readTree(responseJson);
        String content = root.path("choices").path(0).path("message").path("content").asString("").trim();
        if (content.isBlank()) {
            return Set.of();
        }

        int start = content.indexOf('[');
        int end = content.lastIndexOf(']');
        if (start >= 0 && end > start) {
            JsonNode arr = objectMapper.readTree(content.substring(start, end + 1));
            if (arr.isArray()) {
                Set<String> skills = new LinkedHashSet<>();
                for (JsonNode item : arr) {
                    String val = item.asString("").trim();
                    if (!val.isBlank()) {
                        skills.add(val);
                    }
                }
                return skills;
            }
        }

        List<String> fallback = new ArrayList<>();
        for (String token : content.split("[,\\n]+")) {
            String cleaned = token.replaceAll("^[-*\\s\"']+|[\"']+$", "").trim();
            if (!cleaned.isBlank()) {
                fallback.add(cleaned);
            }
        }
        return new LinkedHashSet<>(fallback);
    }
}
