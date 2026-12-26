package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.http.ScraperHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JustJoinItScraperTest {

    @Mock
    private ScraperHttpClient httpClient;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    private JustJoinItScraper scraper;

    @BeforeEach
    void setUp() {
        ScraperProperties props = new ScraperProperties();
        scraper = new JustJoinItScraper(
                httpClient,
                runtimeConfigService,
                props,
                JsonMapper.builder().build()
        );
    }

    @Test
    void parsesStructuredSkillsSeniorityAndFiltersByHoursOldFreshness() {
        when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .maxPages(1)
                .hoursOld(24)
                .pageDelayMs(0L)
                .build());

        String freshTs = java.time.Instant.now().minus(java.time.Duration.ofHours(3)).toString();
        String staleTs = java.time.Instant.now().minus(java.time.Duration.ofHours(72)).toString();

        String json = """
                {
                  "data": [
                    {
                      "slug": "acme-junior-java-warszawa",
                      "title": "Junior Java Developer",
                      "companyName": "Acme PL",
                      "city": "Warszawa",
                      "experienceLevel": "junior",
                      "publishedAt": "%s",
                      "requiredSkills": ["Java", "Spring Boot", "PostgreSQL"],
                      "niceToHaveSkills": [{"name": "Docker", "level": 2}]
                    },
                    {
                      "slug": "stale-junior-offer",
                      "title": "Junior Java Developer Old",
                      "companyName": "OldCo",
                      "city": "Warszawa",
                      "experienceLevel": "junior",
                      "publishedAt": "%s",
                      "requiredSkills": ["Java"]
                    },
                    {
                      "slug": "already-seen-offer",
                      "title": "Mid Java Developer",
                      "companyName": "Other",
                      "city": "Krakow",
                      "experienceLevel": "mid",
                      "publishedAt": "%s",
                      "requiredSkills": ["Java"]
                    }
                  ],
                  "meta": { "from": 0, "totalItems": 3, "next": { "cursor": null, "itemsCount": 3 } }
                }
                """.formatted(freshTs, staleTs, freshTs);

        when(httpClient.fetchText(eq("justjoinit"), anyString(), anyMap())).thenReturn(Optional.of(json));

        assertThat(scraper.buildSearchUrl("Java", "Poland", Set.of(SeniorityLevel.JUNIOR), 0))
                .isEqualTo("https://justjoin.it/api/candidate-api/offers?from=0&itemsCount=50&sortBy=newest&keywords=Java&experienceLevels=junior");

        List<JobPosting> jobs = scraper.scrapeJobs(
                "Java",
                "Poland",
                Set.of(SeniorityLevel.JUNIOR),
                slug -> slug.equals("already-seen-offer")
        );

        assertThat(jobs).hasSize(1);
        JobPosting posting = jobs.get(0);
        assertThat(posting.jobId()).isEqualTo("acme-junior-java-warszawa");
        assertThat(posting.source()).isEqualTo("JustJoinIT");
        assertThat(posting.company()).isEqualTo("Acme PL");
        assertThat(posting.location()).isEqualTo("Warszawa");
        assertThat(posting.seniority()).isEqualTo(SeniorityLevel.JUNIOR);
        assertThat(posting.postedAt()).isNotNull();
        assertThat(posting.url()).isEqualTo("https://justjoin.it/job-offer/acme-junior-java-warszawa");
        assertThat(posting.structuredSkills()).containsExactlyInAnyOrder("Java", "Spring Boot", "PostgreSQL", "Docker");
    }
}
