package com.souprpk.skillscraper.pipeline;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SkillCatalogTest {

    private final SkillCatalog catalog = new SkillCatalog();

    @Test
    void extractsSpecialSymbolSkillsAndAvoidsFalsePositives() {
        String title = "Junior Backend Developer";
        String description = """
                Join the rest of the team in spring 2026! You can go to our Warsaw office.
                We use Java 21, Spring Boot, C++, C#, .NET Core, Node.js, CI/CD, PostgreSQL, and REST APIs.
                """;

        Set<String> found = catalog.extractFromText(title, description);

        assertThat(found).contains(
                "java", "spring_boot", "c++", "c#", ".net", "node.js", "ci/cd", "postgresql", "rest_api"
        );
        assertThat(found).doesNotContain("spring_framework", "go", "typescript");
    }

    @Test
    void doesNotMatchLowercaseRestOrSpringSeason() {
        Set<String> found = catalog.extractFromText(
                "Software Intern",
                "Work with the rest of the engineering group starting in spring next year."
        );

        assertThat(found).doesNotContain("rest_api", "spring_framework");
    }

    @Test
    void handlesNullInputsSafely() {
        assertThat(catalog.extractFromText(null, null)).isEmpty();
        assertThat(catalog.extractFromText("Java Developer", null)).contains("java");
    }

    @Test
    void normalizesAliasesMergesStructuredTagsAndPreservesNewBoardTags() {
        Set<String> skills = catalog.extractAndNormalize(
                "Junior Java Engineer",
                "We use Docker and PostgreSQL",
                List.of(
                        "K8s",
                        "Kubernetes",
                        "Postgres",
                        "SpringBoot",
                        "Amazon Web Services",
                        "Micronaut",
                        "Ktor",
                        "12345",
                        "   ",
                        "This is way too long to be a real skill tag in any job posting anywhere"
                )
        );

        assertThat(skills).containsExactlyInAnyOrder(
                "java",
                "docker",
                "postgresql",
                "kubernetes",
                "spring_boot",
                "aws",
                "micronaut",
                "ktor"
        );
    }

    @Test
    void extractsSoftSkillsInEnglishAndPolishAndSupportsCustomRegexRules() {
        Set<String> soft = catalog.extractFromText(
                "Junior Developer",
                "Strong problem solving, praca w zespole, komunikatywność, and Agile/Scrum experience."
        );
        assertThat(soft).contains("problem_solving", "teamwork", "communication", "agile");

        var custom = java.util.Map.of(
                "rust", List.of("rust", "tokio"),
                "custom_soft", List.of("empathy")
        );
        Set<String> customFound = catalog.extractFromText("Rust Dev", "We use Tokio, Java, and empathy.", custom);
        assertThat(customFound).containsExactlyInAnyOrder("rust", "custom_soft");
        assertThat(customFound).doesNotContain("java");

        Set<String> strict = catalog.normalizeAll(
                List.of("K8s", "Postgres", "Cis-vr", "Power Automate", "VPN"),
                null,
                false
        );
        assertThat(strict).containsExactlyInAnyOrder("kubernetes", "postgresql");
        assertThat(strict).doesNotContain("cis-vr", "power_automate", "vpn");
    }
}
