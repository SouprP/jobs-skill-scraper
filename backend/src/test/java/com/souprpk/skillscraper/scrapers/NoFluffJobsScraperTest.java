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
class NoFluffJobsScraperTest {

    @Mock
    private ScraperHttpClient httpClient;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    private NoFluffJobsScraper scraper;

    @BeforeEach
    void setUp() {
        ScraperProperties props = new ScraperProperties();
        scraper = new NoFluffJobsScraper(
                httpClient,
                runtimeConfigService,
                props,
                JsonMapper.builder().build()
        );
    }

    @Test
    void parsesPostingsTilesSeniorityAndFiltersStaleOffersByHoursOld() {
        when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .maxPages(2)
                .hoursOld(24)
                .pageDelayMs(0L)
                .build());

        long freshEpochMs = java.time.Instant.now().minus(java.time.Duration.ofHours(2)).toEpochMilli();
        long staleEpochMs = java.time.Instant.now().minus(java.time.Duration.ofHours(96)).toEpochMilli();

        String responseJson = """
                {
                  "totalPages": 1,
                  "postings": [
                    {
                      "id": "nfj-123",
                      "name": "TechPol",
                      "title": "Junior Backend Engineer",
                      "url": "junior-backend-engineer-techpol-krakow",
                      "seniority": ["Junior"],
                      "technology": "Java",
                      "posted": %d,
                      "location": {
                        "places": [{"city": "Krakow"}]
                      },
                      "tiles": {
                        "values": [
                          {"type": "requirement", "value": "Spring Boot"},
                          {"type": "requirement", "value": "K8s"},
                          {"type": "category", "value": "backend"}
                        ]
                      }
                    },
                    {
                      "id": "nfj-old",
                      "name": "OldPol",
                      "title": "Junior Java Engineer",
                      "url": "old-offer",
                      "seniority": ["Junior"],
                      "technology": "Java",
                      "posted": %d,
                      "tiles": { "values": [{"type": "requirement", "value": "Java"}] }
                    }
                  ]
                }
                """.formatted(freshEpochMs, staleEpochMs);

        when(httpClient.postJson(eq("nofluffjobs"), org.mockito.ArgumentMatchers.contains("&page=1"), anyString(), anyMap()))
                .thenReturn(Optional.of(responseJson));

        List<JobPosting> jobs = scraper.scrapeJobs(
                "Java",
                "Poland",
                Set.of(SeniorityLevel.INTERN, SeniorityLevel.JUNIOR),
                id -> false
        );

        assertThat(jobs).hasSize(1);
        JobPosting posting = jobs.get(0);
        assertThat(posting.jobId()).isEqualTo("nfj-123");
        assertThat(posting.source()).isEqualTo("NoFluffJobs");
        assertThat(posting.company()).isEqualTo("TechPol");
        assertThat(posting.location()).isEqualTo("Krakow");
        assertThat(posting.seniority()).isEqualTo(SeniorityLevel.JUNIOR);
        assertThat(posting.postedAt()).isNotNull();
        assertThat(posting.url()).isEqualTo("https://nofluffjobs.com/pl/job/junior-backend-engineer-techpol-krakow");
        assertThat(posting.structuredSkills()).containsExactlyInAnyOrder("Java", "Spring Boot", "K8s");
    }
}
