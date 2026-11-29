package com.souprpk.skillscraper.pipeline.extractors;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;

// @Service
// @ConditionalOnProperty(name = "scraper.skill-extractor", havingValue = "regex", matchIfMissing = true)
@Component
public class RegexSkillExtractor implements ISkillExtractor{
    private final Map<String, Pattern> skillPatterns = new LinkedHashMap<>();

    @PostConstruct
    public void init(){
        Map<String, List<String>> skills = new LinkedHashMap<>();

        skills.put("Java", List.of("java", "jdk", "jvm", "java 17", "java 21"));
        skills.put("Kotlin", List.of("kotlin"));
        skills.put("Python", List.of("python", "python3"));
        skills.put("Go", List.of("golang")); // Avoid matching common English word "go"
        skills.put("C#", List.of("c#", "csharp", "c-sharp"));
        skills.put(".NET", List.of(".net", "dotnet", ".net core", "asp.net"));
        skills.put("C++", List.of("c++", "cpp"));
        skills.put("TypeScript", List.of("typescript", "ts"));
        skills.put("JavaScript", List.of("javascript", "ecmascript", "es6"));
        skills.put("SQL", List.of("sql", "pl/sql", "t-sql"));

        // Java / Backend Frameworks
        skills.put("Spring Boot", List.of("spring boot", "springboot", "spring-boot"));
        skills.put("Spring Framework", List.of("spring", "spring mvc", "spring webflux", "spring security", "spring cloud", "spring data"));
        skills.put("Hibernate", List.of("hibernate", "jpa", "orm"));
        skills.put("Node.js", List.of("node.js", "nodejs", "express.js"));
        skills.put("FastAPI", List.of("fastapi"));
        skills.put("Django", List.of("django"));

        // Databases & Caching
        skills.put("PostgreSQL", List.of("postgresql", "postgres", "postgis"));
        skills.put("MySQL", List.of("mysql", "mariadb"));
        skills.put("Oracle DB", List.of("oracle db", "oracle sql", "pl/sql"));
        skills.put("MongoDB", List.of("mongodb", "mongo", "nosql"));
        skills.put("Redis", List.of("redis", "redisson"));
        skills.put("Elasticsearch", List.of("elasticsearch", "elastic search", "elk", "opensearch"));
        skills.put("Cassandra", List.of("cassandra"));
        skills.put("Neo4j", List.of("neo4j", "cypher", "graph database"));

        // Messaging & Streaming
        skills.put("Kafka", List.of("kafka", "apache kafka", "kafka streams"));
        skills.put("RabbitMQ", List.of("rabbitmq", "amqp"));

        // Cloud & DevOps
        skills.put("Docker", List.of("docker", "containerization", "testcontainers"));
        skills.put("Kubernetes", List.of("kubernetes", "k8s", "eks", "aks", "gke", "helm", "openshift"));
        skills.put("AWS", List.of("aws", "amazon web services", "ec2", "s3", "lambda", "dynamodb", "rds", "sqs"));
        skills.put("Azure", List.of("azure", "microsoft azure"));
        skills.put("GCP", List.of("gcp", "google cloud"));
        skills.put("Terraform", List.of("terraform", "iac"));
        skills.put("CI/CD", List.of("ci/cd", "github actions", "gitlab ci", "jenkins", "argocd"));
        skills.put("Linux", List.of("linux", "unix", "bash"));

        // Architecture, Testing & Observability
        skills.put("Microservices", List.of("microservices", "micro-services"));
        skills.put("REST API", List.of("rest", "restful", "rest api", "openapi", "swagger"));
        skills.put("GraphQL", List.of("graphql"));
        skills.put("gRPC", List.of("grpc", "protobuf"));
        skills.put("JUnit", List.of("junit", "junit5", "mockito", "tdd"));
        skills.put("Prometheus", List.of("prometheus"));
        skills.put("Grafana", List.of("grafana"));

        // Frontend
        skills.put("React", List.of("react", "reactjs", "react.js", "next.js", "nextjs"));
        skills.put("Angular", List.of("angular", "angularjs"));
        skills.put("Vue.js", List.of("vue", "vue.js", "vuejs"));

        skills.forEach((skill, alliases) -> {
            String joinedAliases = alliases.stream()
                    .map(Pattern::quote)
                    .reduce((a, b) -> a + "|" + b)
                    .orElse("");

            // workarounds for symbols like +, #, etc
            String regex = "(?i)(?<![a-zA-Z0-9_])(" + joinedAliases + ")(?![a-zA-Z0-9_])";
            skillPatterns.put(skill, Pattern.compile(regex));
        });
    }

    @Override
    public Set<String> extractSkills(String jobTitle, String jobDescription) {
        String combinedText = (jobTitle + "\n" + jobDescription);
        Set<String> foundSkills = new LinkedHashSet<>();

        skillPatterns.forEach((skill, pattern) -> {
            if(pattern.matcher(combinedText).find())
                foundSkills.add(skill);
        });

        return foundSkills;
    }
}
