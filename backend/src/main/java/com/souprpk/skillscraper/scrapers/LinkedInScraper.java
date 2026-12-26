package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.http.ScrapeBlockedException;
import com.souprpk.skillscraper.http.ScraperHttpClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Scrapes public LinkedIn guest job search and detail endpoints without authentication,
 * applying pre-fetch seniority & duplicate filtering to minimize detail HTTP requests.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LinkedInScraper implements JobScraperStrategy {

    private static final String SEARCH_BASE_URL =
            "https://www.linkedin.com/jobs-guest/jobs/api/seeMoreJobPostings/search";
    private static final String DETAIL_BASE_URL =
            "https://www.linkedin.com/jobs-guest/jobs/api/jobPosting/";

    private final ScraperHttpClient httpClient;
    private final RuntimeConfigService runtimeConfigService;

    @Override
    public String getSourceKey() {
        return "linkedin";
    }

    @Override
    public String getSourceName() {
        return "LinkedIn";
    }

    @Override
    public List<JobPosting> scrapeJobs(
            String keyword,
            String location,
            Set<SeniorityLevel> seniorities,
            Predicate<String> alreadySeenJobId,
            BiPredicate<String, String> alreadySeenCompanyTitle,
            Consumer<JobPosting> onJobScraped
    ) {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        int maxPages = Math.max(1, config.getMaxPages());
        int hoursOld = config.getHoursOld();
        List<JobPosting> results = new ArrayList<>();
        ScraperHtmlUtils.RunDedup dedup = new ScraperHtmlUtils.RunDedup(alreadySeenJobId, alreadySeenCompanyTitle);
        int startOffset = 0;

        for (int page = 0; page < maxPages; page++) {
            if (page > 0) {
                httpClient.pauseBetweenPages();
            }

            String searchUrl = buildSearchUrl(keyword, location, seniorities, startOffset, hoursOld);
            Optional<String> searchHtmlOpt;
            try {
                searchHtmlOpt = httpClient.fetchText(getSourceKey(), searchUrl);
            } catch (ScrapeBlockedException ex) {
                if (results.isEmpty()) {
                    throw ex;
                }
                log.warn("[LinkedIn] Blocked/rate-limited on search page {} (HTTP {}): {}. Returning {} partial jobs.",
                        page, ex.getStatusCode(), ex.getMessage(), results.size());
                break;
            }

            if (searchHtmlOpt.isEmpty() || searchHtmlOpt.get().isBlank()) {
                break;
            }

            Document doc = Jsoup.parse(searchHtmlOpt.get());
            Elements jobCards = doc.select("div.job-search-card");
            if (jobCards.isEmpty()) {
                log.debug("[LinkedIn] No job cards found on page {} (start={}), stopping pagination.", page, startOffset);
                break;
            }

            boolean blockedMidPage = false;
            int unseenCardsOnPage = 0;
            for (Element card : jobCards) {
                try {
                    String jobId = extractJobId(card);
                    if (jobId == null || jobId.isBlank()) {
                        continue;
                    }
                    if (!dedup.markJobId(jobId)) {
                        log.debug("[LinkedIn] Skipping already-seen job {}", jobId);
                        continue;
                    }

                    String title = card.select("h3.base-search-card__title").text().trim();
                    String company = card.select("h4.base-search-card__subtitle").text().trim();
                    String jobLocation = card.select("span.job-search-card__location").text().trim();
                    String rawUrl = card.select("a.base-card__full-link").attr("href");
                    String cleanUrl = rawUrl.isBlank() ? "" : rawUrl.split("\\?")[0];
                    String rawDate = card.select("time").attr("datetime").trim();
                    Instant postedAt = ScraperHtmlUtils.parseTimestamp(rawDate);

                    // pre-fetch seniority rejection based on title before making a detail http request
                    SeniorityLevel titleSeniority = SeniorityLevel.inferFromTitle(title);
                    if (!titleSeniority.matchesFilter(seniorities)) {
                        log.debug("[LinkedIn] Skipping [{}] at [{}] before detail fetch: seniority {} not in {}",
                                title, company, titleSeniority, seniorities);
                        continue;
                    }

                    // pre-fetch (company, title) dedup to avoid re-fetching reposted multi-city listings
                    if (!dedup.markCompanyTitle(company, title)) {
                        log.debug("[LinkedIn] Skipping duplicate (company, title) before detail fetch: [{}] at [{}]",
                                title, company);
                        continue;
                    }

                    unseenCardsOnPage++;
                    LinkedInJobDetail detail = fetchJobDetail(jobId);
                    SeniorityLevel resolvedSeniority = resolveSeniority(titleSeniority, detail.criteriaSeniority());
                    if (!resolvedSeniority.matchesFilter(seniorities)) {
                        log.debug("[LinkedIn] Skipping [{}] at [{}] after detail criteria check: seniority {} not in {}",
                                title, company, resolvedSeniority, seniorities);
                        continue;
                    }

                    if (detail.description() != null && !detail.description().isBlank()) {
                        JobPosting posting = new JobPosting(
                                jobId,
                                getSourceName(),
                                company,
                                title,
                                jobLocation.isBlank() ? location : jobLocation,
                                cleanUrl,
                                detail.description(),
                                resolvedSeniority,
                                Set.of(),
                                postedAt
                        );
                        results.add(posting);
                        // stream immediately so neo4j persistence doesn't wait for all 20 pages to finish
                        if (onJobScraped != null) {
                            onJobScraped.accept(posting);
                        }
                        log.info("[LinkedIn] Scraped job [{}] at [{}] ({})", title, company, resolvedSeniority);
                    }
                } catch (ScrapeBlockedException ex) {
                    log.warn("[LinkedIn] Blocked/rate-limited fetching job detail (HTTP {}): {}. Stopping source for this keyword.",
                            ex.getStatusCode(), ex.getMessage());
                    blockedMidPage = true;
                    break;
                } catch (Exception ex) {
                    // bail out right away when the user clicks stop instead of looping over remaining cards
                    if (Thread.currentThread().isInterrupted()) {
                        blockedMidPage = true;
                        break;
                    }
                    log.warn("[LinkedIn] Failed to parse job card, skipping: {}", ex.getMessage());
                }
            }

            // stop paginating early if every card on this page was already seen or filtered out
            if (blockedMidPage || unseenCardsOnPage == 0) {
                break;
            }
            startOffset += jobCards.size();
        }

        return results;
    }

    /**
     * Builds the LinkedIn guest search URL with seniority query augmentation, {@code f_TPR}, and {@code f_E}.
     */
    String buildSearchUrl(String keyword, String location, Set<SeniorityLevel> seniorities, int startOffset, int hoursOld) {
        String effectiveKeyword = SeniorityLevel.augmentKeywordWithSeniority(keyword, seniorities);
        StringBuilder sb = new StringBuilder(SEARCH_BASE_URL)
                .append("?keywords=").append(URLEncoder.encode(effectiveKeyword, StandardCharsets.UTF_8))
                .append("&location=").append(URLEncoder.encode(location, StandardCharsets.UTF_8));

        if (hoursOld > 0) {
            sb.append("&f_TPR=r").append(hoursOld * 3600L);
        }

        String experienceParam = mapExperienceLevels(seniorities);
        if (!experienceParam.isBlank()) {
            sb.append("&f_E=").append(experienceParam);
        }

        sb.append("&start=").append(Math.max(0, startOffset));
        return sb.toString();
    }

    String mapExperienceLevels(Set<SeniorityLevel> seniorities) {
        if (seniorities == null || seniorities.isEmpty()) {
            return "";
        }
        Set<String> codes = new TreeSet<>();
        for (SeniorityLevel level : seniorities) {
            switch (level) {
                case INTERN -> codes.add("1");
                case JUNIOR -> codes.add("2");
                case MID -> codes.add("3");
                case SENIOR -> codes.add("4");
                case LEAD -> codes.add("5");
                case UNKNOWN -> {
                }
            }
        }
        return codes.stream().collect(Collectors.joining(","));
    }

    private SeniorityLevel resolveSeniority(SeniorityLevel titleSeniority, SeniorityLevel criteriaSeniority) {
        if (titleSeniority != null && titleSeniority != SeniorityLevel.UNKNOWN) {
            return titleSeniority;
        }
        if (criteriaSeniority != null && criteriaSeniority != SeniorityLevel.UNKNOWN) {
            return criteriaSeniority;
        }
        return SeniorityLevel.UNKNOWN;
    }

    private String extractJobId(Element card) {
        String urn = card.attr("data-entity-urn");
        if (!urn.isBlank() && urn.contains(":")) {
            return urn.substring(urn.lastIndexOf(':') + 1).trim();
        }
        String link = card.select("a.base-card__full-link").attr("href");
        if (!link.isBlank()) {
            String clean = link.split("\\?")[0];
            int lastDash = clean.lastIndexOf('-');
            if (lastDash >= 0 && lastDash + 1 < clean.length()) {
                String candidate = clean.substring(lastDash + 1).replaceAll("\\D", "");
                if (!candidate.isBlank()) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * Fetches the public LinkedIn detail HTML for a single posting and extracts both its description
     * and its structured "Seniority level" criteria item.
     */
    LinkedInJobDetail fetchJobDetail(String jobId) {
        String detailUrl = DETAIL_BASE_URL + URLEncoder.encode(jobId, StandardCharsets.UTF_8);
        Optional<String> detailHtmlOpt = httpClient.fetchText(getSourceKey(), detailUrl);
        if (detailHtmlOpt.isEmpty()) {
            return new LinkedInJobDetail("", SeniorityLevel.UNKNOWN);
        }
        Document detailDoc = Jsoup.parse(detailHtmlOpt.get());
        Element descElement = detailDoc.selectFirst("div.show-more-less-html__markup");
        if (descElement == null) {
            descElement = detailDoc.selectFirst("section.show-more-less-html");
        }
        String description = ScraperHtmlUtils.extractCleanText(descElement);
        SeniorityLevel criteriaSeniority = extractCriteriaSeniority(detailDoc);
        return new LinkedInJobDetail(description, criteriaSeniority);
    }

    SeniorityLevel extractCriteriaSeniority(Document detailDoc) {
        Elements items = detailDoc.select("li.description__job-criteria-item");
        for (Element item : items) {
            String header = item.select("h3.description__job-criteria-subheader").text().trim().toLowerCase(Locale.ROOT);
            if (header.contains("seniority") || header.contains("poziom") || header.contains("experience")) {
                String value = item.select("span.description__job-criteria-text").text().trim();
                SeniorityLevel parsed = SeniorityLevel.parseLinkedInCriteria(value);
                if (parsed != SeniorityLevel.UNKNOWN) {
                    return parsed;
                }
            }
        }
        return SeniorityLevel.UNKNOWN;
    }

    record LinkedInJobDetail(String description, SeniorityLevel criteriaSeniority) {}
}
