package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.http.ScrapeBlockedException;
import com.souprpk.skillscraper.http.ScraperHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LinkedInScraperTest {

    @Mock
    private ScraperHttpClient httpClient;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    private LinkedInScraper scraper;

    @BeforeEach
    void setUp() {
        scraper = new LinkedInScraper(httpClient, runtimeConfigService);
    }

    @Test
    void paginatesWithIncrementingStartOffsetAugmentsQueryAndSkipsAlreadySeenJobs() {
        RuntimeScraperConfig config = RuntimeScraperConfig.builder()
                .maxPages(2)
                .hoursOld(24)
                .pageDelayMs(0L)
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(config);

        String page0Html = """
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:101">
                    <h3 class="base-search-card__title">Junior Java Developer</h3>
                    <h4 class="base-search-card__subtitle">Acme Poland</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <time datetime="2026-12-24">Today</time>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/101?tracking=xyz">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:102">
                    <h3 class="base-search-card__title">Java Intern</h3>
                    <h4 class="base-search-card__subtitle">Beta Corp</h4>
                    <span class="job-search-card__location">Krakow</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/102?tracking=abc">View</a>
                </div>
                """;
        String page1Html = """
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:103">
                    <h3 class="base-search-card__title">Backend Graduate</h3>
                    <h4 class="base-search-card__subtitle">Gamma Sp. z o.o.</h4>
                    <span class="job-search-card__location">Gdansk</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/103">View</a>
                </div>
                """;

        when(httpClient.fetchText(eq("linkedin"), contains("start=0"))).thenReturn(Optional.of(page0Html));
        when(httpClient.fetchText(eq("linkedin"), contains("start=2"))).thenReturn(Optional.of(page1Html));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/101")))
                .thenReturn(Optional.of("<div class='show-more-less-html__markup'>Java<br>Spring Boot<ul><li>Docker</li></ul></div>"));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/103")))
                .thenReturn(Optional.of("<div class='show-more-less-html__markup'>PostgreSQL and Kafka</div>"));

        Set<SeniorityLevel> filter = Set.of(SeniorityLevel.INTERN, SeniorityLevel.JUNIOR);
        List<JobPosting> jobs = scraper.scrapeJobs("Java", "Poland", filter, id -> id.equals("102"));

        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).jobId()).isEqualTo("101");
        assertThat(jobs.get(0).url()).isEqualTo("https://pl.linkedin.com/jobs/view/101");
        assertThat(jobs.get(0).descHtml()).contains("Java", "Spring Boot", "Docker");
        assertThat(jobs.get(0).seniority()).isEqualTo(SeniorityLevel.JUNIOR);
        assertThat(jobs.get(0).postedAt()).isEqualTo(java.time.Instant.parse("2026-12-24T00:00:00Z"));
        assertThat(jobs.get(1).jobId()).isEqualTo("103");

        verify(httpClient, never()).fetchText(eq("linkedin"), contains("/jobPosting/102"));
        verify(httpClient).fetchText(eq("linkedin"), contains("f_E=1,2&start=0"));
        verify(httpClient).fetchText(eq("linkedin"), contains("f_E=1,2&start=2"));
        verify(httpClient, org.mockito.Mockito.times(2)).fetchText(eq("linkedin"), contains("junior"));
    }

    @Test
    void rejectsSeniorAndLeadTitlesBeforeFetchingDetailsAndFiltersDetailCriteriaAndDuplicateCompanyTitle() {
        RuntimeScraperConfig config = RuntimeScraperConfig.builder()
                .maxPages(1)
                .pageDelayMs(0L)
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(config);

        String pageHtml = """
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:301">
                    <h3 class="base-search-card__title">Senior Java Developer</h3>
                    <h4 class="base-search-card__subtitle">UBS</h4>
                    <span class="job-search-card__location">Krakow</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/301">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:302">
                    <h3 class="base-search-card__title">Principal Engineer</h3>
                    <h4 class="base-search-card__subtitle">EY</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/302">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:303">
                    <h3 class="base-search-card__title">Java Developer</h3>
                    <h4 class="base-search-card__subtitle">HiddenSeniorCorp</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/303">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:304">
                    <h3 class="base-search-card__title">Backend Developer</h3>
                    <h4 class="base-search-card__subtitle">CleanCorp</h4>
                    <span class="job-search-card__location">Gdansk</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/304">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:305">
                    <h3 class="base-search-card__title">Backend Developer</h3>
                    <h4 class="base-search-card__subtitle">CleanCorp</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/305">View</a>
                </div>
                """;

        String midSeniorDetail = """
                <div class="show-more-less-html__markup">Java and Spring Boot</div>
                <ul class="description__job-criteria-list">
                  <li class="description__job-criteria-item">
                    <h3 class="description__job-criteria-subheader">Seniority level</h3>
                    <span class="description__job-criteria-text">Mid-Senior level</span>
                  </li>
                </ul>
                """;
        String unknownDetail = """
                <div class="show-more-less-html__markup">Java and PostgreSQL</div>
                """;

        when(httpClient.fetchText(eq("linkedin"), contains("start=0"))).thenReturn(Optional.of(pageHtml));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/303"))).thenReturn(Optional.of(midSeniorDetail));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/304"))).thenReturn(Optional.of(unknownDetail));

        Set<SeniorityLevel> filter = Set.of(SeniorityLevel.INTERN, SeniorityLevel.JUNIOR);
        List<JobPosting> jobs = scraper.scrapeJobs("Java", "Poland", filter, id -> false, (c, t) -> false);

        // 301 (Senior) and 302 (Principal/Lead) never fetched details
        verify(httpClient, never()).fetchText(eq("linkedin"), contains("/jobPosting/301"));
        verify(httpClient, never()).fetchText(eq("linkedin"), contains("/jobPosting/302"));
        // 305 duplicate (CleanCorp, Backend Developer) never fetched details
        verify(httpClient, never()).fetchText(eq("linkedin"), contains("/jobPosting/305"));

        // 303 rejected after detail page revealed Mid-Senior level; only 304 (UNKNOWN) kept
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).jobId()).isEqualTo("304");
        assertThat(jobs.get(0).seniority()).isEqualTo(SeniorityLevel.UNKNOWN);
    }

    @Test
    void returnsPartialResultsWhenBlockedMidRun() {
        RuntimeScraperConfig config = RuntimeScraperConfig.builder()
                .maxPages(2)
                .pageDelayMs(0L)
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(config);

        String page0Html = """
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:201">
                    <h3 class="base-search-card__title">Junior Java</h3>
                    <h4 class="base-search-card__subtitle">Acme</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/201">View</a>
                </div>
                <div class="job-search-card" data-entity-urn="urn:li:jobPosting:202">
                    <h3 class="base-search-card__title">Junior Spring</h3>
                    <h4 class="base-search-card__subtitle">Acme</h4>
                    <span class="job-search-card__location">Warsaw</span>
                    <a class="base-card__full-link" href="https://pl.linkedin.com/jobs/view/202">View</a>
                </div>
                """;

        when(httpClient.fetchText(eq("linkedin"), contains("start=0"))).thenReturn(Optional.of(page0Html));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/201")))
                .thenReturn(Optional.of("<div class='show-more-less-html__markup'>Java Redis</div>"));
        when(httpClient.fetchText(eq("linkedin"), contains("/jobPosting/202")))
                .thenThrow(new ScrapeBlockedException("linkedin", 429, "Rate limited"));

        java.util.List<JobPosting> streamed = new java.util.ArrayList<>();
        List<JobPosting> jobs = scraper.scrapeJobs(
                "Java", "Poland", Set.of(SeniorityLevel.JUNIOR), id -> false, (c, t) -> false, streamed::add);

        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).jobId()).isEqualTo("201");
        assertThat(streamed).containsExactly(jobs.get(0));
    }
}
