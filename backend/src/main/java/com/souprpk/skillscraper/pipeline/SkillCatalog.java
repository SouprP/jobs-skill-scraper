package com.souprpk.skillscraper.pipeline;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Single source of truth for both regex skill extraction from free text (with runtime-configurable rules)
 * and canonical alias normalization of structured job-board / LLM tags.
 */
@Component
public class SkillCatalog {

    private static final int MAX_SKILL_LENGTH = 40;
    private static final Pattern PURELY_NUMERIC = Pattern.compile("^\\d+([.,]\\d+)?$");
    private static final Pattern VALID_SKILL_CHARS = Pattern.compile("^[a-z0-9_.+#/-]+$");
    private static final Pattern CASE_SENSITIVE_REST = Pattern.compile("(?<![a-zA-Z0-9_])REST(?![a-zA-Z0-9_])");

    private final Map<String, Pattern> defaultRegexPatterns = new LinkedHashMap<>();
    private final Map<String, String> defaultAliasMap = new LinkedHashMap<>();
    private volatile CompiledRuleSet cachedCustomRules;

    public SkillCatalog() {
        Map<String, List<String>> defaults = defaultRegexSkills();
        Map<String, List<String>> extraNormalizationAliases = extraAliases();
        defaults.forEach((canonical, regexTerms) -> {
            List<String> aliases = new ArrayList<>(regexTerms);
            List<String> extra = extraNormalizationAliases.get(canonical);
            if (extra != null) {
                aliases.addAll(extra);
            }
            registerInto(defaultRegexPatterns, defaultAliasMap, canonical, regexTerms, aliases);
        });
    }

    /**
     * Built-in default regex skill rules (technical + soft skills) used when no custom rules are saved.
     */
    public static Map<String, List<String>> defaultRegexSkills() {
        Map<String, List<String>> rules = new LinkedHashMap<>();

        // languages
        rules.put("java", List.of("java", "jdk", "jvm", "java 8", "java 11", "java 17", "java 21", "java 25"));
        rules.put("kotlin", List.of("kotlin"));
        rules.put("python", List.of("python", "python3", "python 3"));
        rules.put("go", List.of("golang"));
        rules.put("c#", List.of("c#", "csharp", "c-sharp"));
        rules.put(".net", List.of(".net", "dotnet", ".net core", "asp.net", "asp.net core"));
        rules.put("c++", List.of("c++", "cpp"));
        rules.put("typescript", List.of("typescript"));
        rules.put("javascript", List.of("javascript", "ecmascript", "es6"));
        rules.put("sql", List.of("sql", "pl/sql", "t-sql"));

        // backend frameworks
        rules.put("spring_boot", List.of("spring boot", "springboot", "spring-boot"));
        rules.put("spring_framework", List.of(
                "spring framework", "spring mvc", "spring webflux", "spring security",
                "spring cloud", "spring data", "spring batch", "spring integration"
        ));
        rules.put("hibernate", List.of("hibernate", "jpa"));
        rules.put("node.js", List.of("node.js", "nodejs", "express.js"));
        rules.put("fastapi", List.of("fastapi"));
        rules.put("django", List.of("django"));

        // databases & caching
        rules.put("postgresql", List.of("postgresql", "postgres", "postgis"));
        rules.put("mysql", List.of("mysql", "mariadb"));
        rules.put("oracle_db", List.of("oracle db", "oracle sql", "pl/sql"));
        rules.put("mongodb", List.of("mongodb", "mongo"));
        rules.put("redis", List.of("redis", "redisson"));
        rules.put("elasticsearch", List.of("elasticsearch", "elastic search", "opensearch"));
        rules.put("cassandra", List.of("cassandra"));
        rules.put("neo4j", List.of("neo4j", "cypher", "graph database"));

        // messaging & streaming
        rules.put("kafka", List.of("kafka", "apache kafka", "kafka streams"));
        rules.put("rabbitmq", List.of("rabbitmq", "amqp"));

        // cloud & devops
        rules.put("docker", List.of("docker", "containerization", "testcontainers"));
        rules.put("kubernetes", List.of("kubernetes", "k8s", "eks", "aks", "gke", "helm", "openshift"));
        rules.put("aws", List.of("aws", "amazon web services", "ec2", "s3", "dynamodb", "rds", "sqs"));
        rules.put("azure", List.of("azure", "microsoft azure"));
        rules.put("gcp", List.of("gcp", "google cloud", "google cloud platform"));
        rules.put("terraform", List.of("terraform"));
        rules.put("ci/cd", List.of("ci/cd", "github actions", "gitlab ci", "jenkins", "argocd"));
        rules.put("linux", List.of("linux", "unix", "bash"));
        rules.put("git", List.of("git", "github", "gitlab"));
        rules.put("maven", List.of("maven"));
        rules.put("gradle", List.of("gradle"));

        // architecture, testing & observability
        rules.put("microservices", List.of("microservices", "micro-services"));
        rules.put("rest_api", List.of("restful", "rest api", "rest-api", "openapi", "swagger"));
        rules.put("graphql", List.of("graphql"));
        rules.put("grpc", List.of("grpc", "protobuf"));
        rules.put("junit", List.of("junit", "junit5", "mockito"));
        rules.put("prometheus", List.of("prometheus"));
        rules.put("grafana", List.of("grafana"));
        rules.put("opentelemetry", List.of("opentelemetry", "otel"));

        // frontend
        rules.put("react", List.of("react", "reactjs", "react.js", "next.js", "nextjs"));
        rules.put("angular", List.of("angular", "angularjs"));
        rules.put("vue.js", List.of("vue", "vue.js", "vuejs"));

        // soft skills & methodologies (en + pl)
        rules.put("communication", List.of(
                "communication", "communication skills", "komunikacja", "komunikatywność", "komunikatywnosc"
        ));
        rules.put("teamwork", List.of(
                "teamwork", "team player", "collaboration", "praca w zespole", "praca zespołowa", "współpraca"
        ));
        rules.put("problem_solving", List.of(
                "problem solving", "problem-solving", "rozwiązywanie problemów"
        ));
        rules.put("critical_thinking", List.of(
                "critical thinking", "myślenie krytyczne"
        ));
        rules.put("analytical_thinking", List.of(
                "analytical thinking", "analytical skills", "myślenie analityczne", "zdolności analityczne"
        ));
        rules.put("time_management", List.of(
                "time management", "zarządzanie czasem"
        ));
        rules.put("leadership", List.of(
                "leadership", "team leadership", "przywództwo"
        ));
        rules.put("mentoring", List.of("mentoring", "coaching"));
        rules.put("agile", List.of("agile", "scrum", "kanban"));
        rules.put("adaptability", List.of("adaptability", "flexibility", "elastyczność"));
        rules.put("attention_to_detail", List.of("attention to detail", "dokładność", "skrupulatność"));
        rules.put("proactivity", List.of("proactivity", "proactive", "proaktywność", "self-starter", "samodzielność"));
        rules.put("presentation_skills", List.of("presentation skills", "umiejętności prezentacyjne"));
        rules.put("customer_support", List.of("customer support", "technical support", "wsparcie klienta"));

        return rules;
    }

    /**
     * Extra aliases used only for structured tag / LLM normalization (not free-text regex),
     * avoiding false positives on everyday English words like "go", "rest", or "spring".
     */
    private static Map<String, List<String>> extraAliases() {
        Map<String, List<String>> extras = new LinkedHashMap<>();
        extras.put("go", List.of("go"));
        extras.put(".net", List.of("net core"));
        extras.put("javascript", List.of("js"));
        extras.put("sql", List.of("tsql", "plsql"));
        extras.put("spring_framework", List.of("spring"));
        extras.put("hibernate", List.of("spring data jpa"));
        extras.put("node.js", List.of("node js", "node", "expressjs"));
        extras.put("fastapi", List.of("fast api"));
        extras.put("oracle_db", List.of("oracle"));
        extras.put("elasticsearch", List.of("elk"));
        extras.put("cassandra", List.of("apache cassandra"));
        extras.put("rabbitmq", List.of("rabbit mq"));
        extras.put("aws", List.of("amazon aws"));
        extras.put("azure", List.of("ms azure"));
        extras.put("ci/cd", List.of("cicd", "ci cd"));
        extras.put("git", List.of("bitbucket"));
        extras.put("maven", List.of("apache maven"));
        extras.put("microservices", List.of("micro services"));
        extras.put("rest_api", List.of("rest"));
        extras.put("junit", List.of("junit 5"));
        return extras;
    }

    private static void registerInto(
            Map<String, Pattern> targetPatterns,
            Map<String, String> targetAliases,
            String canonical,
            List<String> regexTerms,
            List<String> normalizationAliases
    ) {
        if (canonical == null || canonical.isBlank() || regexTerms == null || regexTerms.isEmpty()) {
            return;
        }
        String joined = regexTerms.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(String::trim)
                .map(Pattern::quote)
                .reduce((a, b) -> a + "|" + b)
                .orElse("");
        if (!joined.isEmpty()) {
            targetPatterns.put(canonical, Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])(" + joined + ")(?![\\p{L}\\p{N}_])"));
        }

        targetAliases.put(canonical, canonical);
        if (normalizationAliases != null) {
            for (String alias : normalizationAliases) {
                if (alias == null || alias.isBlank()) {
                    continue;
                }
                String key = basicClean(alias);
                if (!key.isBlank()) {
                    targetAliases.put(key, canonical);
                    targetAliases.put(key.replace('_', ' '), canonical);
                }
            }
        }
    }

    public Set<String> extractAndNormalize(String jobTitle, String jobDescription, Collection<String> structuredSkills) {
        return extractAndNormalize(jobTitle, jobDescription, structuredSkills, null);
    }

    public Set<String> extractAndNormalize(
            String jobTitle,
            String jobDescription,
            Collection<String> structuredSkills,
            Map<String, List<String>> customRules
    ) {
        Set<String> result = new LinkedHashSet<>();
        if (structuredSkills != null) {
            result.addAll(normalizeAll(structuredSkills, customRules));
        }
        result.addAll(extractFromText(jobTitle, jobDescription, customRules));
        return result;
    }

    public Set<String> extractFromText(String jobTitle, String jobDescription) {
        return extractFromText(jobTitle, jobDescription, null);
    }

    /**
     * Extracts canonical skills from a job title and free-text description using compiled regex rules.
     *
     * @param jobTitle       job title
     * @param jobDescription plain-text job description
     * @param customRules    optional runtime-configured rules; {@code null} uses built-in defaults
     * @return set of matched canonical skill IDs
     */
    public Set<String> extractFromText(
            String jobTitle,
            String jobDescription,
            Map<String, List<String>> customRules
    ) {
        String combined = (jobTitle != null ? jobTitle : "") + "\n" + (jobDescription != null ? jobDescription : "");
        if (combined.isBlank()) {
            return Set.of();
        }

        Map<String, Pattern> activePatterns = resolvePatterns(customRules);
        Set<String> found = new LinkedHashSet<>();

        activePatterns.forEach((skill, pattern) -> {
            if (pattern.matcher(combined).find()) {
                found.add(skill);
            }
        });
        // match uppercase REST separately so normal prose like "rest of the team" doesn't trigger rest_api
        if (activePatterns.containsKey("rest_api") && CASE_SENSITIVE_REST.matcher(combined).find()) {
            found.add("rest_api");
        }
        return found;
    }

    public Set<String> normalizeAll(Collection<String> rawSkills) {
        return normalizeAll(rawSkills, null, true);
    }

    public Set<String> normalizeAll(Collection<String> rawSkills, Map<String, List<String>> customRules) {
        return normalizeAll(rawSkills, customRules, true);
    }

    /**
     * Normalizes a collection of raw job-board or LLM skill strings into canonical skill IDs.
     *
     * @param rawSkills        raw skill names or tags
     * @param customRules      optional custom rule map for alias lookup
     * @param allowUnknownTags when {@code false}, tags not present in the catalog are discarded
     * @return deduplicated set of normalized skill IDs
     */
    public Set<String> normalizeAll(
            Collection<String> rawSkills,
            Map<String, List<String>> customRules,
            boolean allowUnknownTags
    ) {
        Set<String> normalized = new LinkedHashSet<>();
        if (rawSkills == null) {
            return normalized;
        }
        Map<String, String> aliases = resolveAliases(customRules);
        for (String raw : rawSkills) {
            normalizeWithAliases(raw, aliases, allowUnknownTags).ifPresent(normalized::add);
        }
        return normalized;
    }

    public Optional<String> normalize(String raw) {
        return normalizeWithAliases(raw, defaultAliasMap, true);
    }

    private Optional<String> normalizeWithAliases(String raw, Map<String, String> aliasMap, boolean allowUnknownTags) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.trim().replaceAll("\\s+", " ");
        if (trimmed.length() > MAX_SKILL_LENGTH) {
            return Optional.empty();
        }

        String lowerSpaced = trimmed.toLowerCase(Locale.ROOT);
        if (aliasMap.containsKey(lowerSpaced)) {
            return Optional.of(aliasMap.get(lowerSpaced));
        }

        String cleaned = basicClean(lowerSpaced);
        if (cleaned.isBlank() || PURELY_NUMERIC.matcher(cleaned).matches()) {
            return Optional.empty();
        }
        if (aliasMap.containsKey(cleaned)) {
            return Optional.of(aliasMap.get(cleaned));
        }

        if (!allowUnknownTags) {
            return Optional.empty();
        }

        // preserve newly discovered structured tags from job boards when enabled
        return VALID_SKILL_CHARS.matcher(cleaned).matches() ? Optional.of(cleaned) : Optional.empty();
    }

    private Map<String, Pattern> resolvePatterns(Map<String, List<String>> customRules) {
        if (customRules == null) {
            return defaultRegexPatterns;
        }
        return getOrCompile(customRules).patterns();
    }

    private Map<String, String> resolveAliases(Map<String, List<String>> customRules) {
        if (customRules == null) {
            return defaultAliasMap;
        }
        return getOrCompile(customRules).aliases();
    }

    private CompiledRuleSet getOrCompile(Map<String, List<String>> customRules) {
        CompiledRuleSet current = cachedCustomRules;
        if (current != null && current.sourceRules().equals(customRules)) {
            return current;
        }
        Map<String, Pattern> compiledPatterns = new LinkedHashMap<>();
        Map<String, String> compiledAliases = new LinkedHashMap<>();
        Map<String, List<String>> snapshot = new LinkedHashMap<>();
        Map<String, List<String>> extras = extraAliases();

        customRules.forEach((rawKey, terms) -> {
            String key = basicClean(rawKey);
            if (key.isBlank() || terms == null || terms.isEmpty()) {
                return;
            }
            List<String> cleanTerms = terms.stream()
                    .filter(t -> t != null && !t.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
            if (cleanTerms.isEmpty()) {
                return;
            }
            snapshot.put(key, cleanTerms);
            List<String> allAliases = new ArrayList<>(cleanTerms);
            List<String> extra = extras.get(key);
            if (extra != null) {
                allAliases.addAll(extra);
            }
            registerInto(compiledPatterns, compiledAliases, key, cleanTerms, allAliases);
        });

        CompiledRuleSet built = new CompiledRuleSet(snapshot, compiledPatterns, compiledAliases);
        cachedCustomRules = built;
        return built;
    }

    public static String cleanSkillKey(String input) {
        return basicClean(input != null ? input : "");
    }

    private static String basicClean(String input) {
        return input.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "_")
                .replaceAll("^[_-]+|[_-]+$", "");
    }

    private record CompiledRuleSet(
            Map<String, List<String>> sourceRules,
            Map<String, Pattern> patterns,
            Map<String, String> aliases
    ) {}
}
