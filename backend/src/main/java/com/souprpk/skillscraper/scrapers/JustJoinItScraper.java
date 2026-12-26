package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.http.ScrapeBlockedException;
import com.souprpk.skillscraper.http.ScraperHttpClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Scrapes JustJoinIT's public candidate JSON API with cursor pagination, structured skill tags,
 * experience-level filtering, and newest-first freshness cutoff stopping.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JustJoinItScraper implements JobScraperStrategy {

    private static final int PAGE_SIZE = 50;

    private final ScraperHttpClient httpClient;
    private final RuntimeConfigService runtimeConfigService;
    private final ScraperProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    public String getSourceKey() {
        return "justjoinit";
    }

    @Override
    public String getSourceName() {
        return "JustJoinIT";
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
        Instant cutoff = ScraperHtmlUtils.computeFreshnessCutoff(config.getHoursOld());
        List<JobPosting> results = new ArrayList<>();
        ScraperHtmlUtils.RunDedup dedup = new ScraperHtmlUtils.RunDedup(alreadySeenJobId, alreadySeenCompanyTitle);

        Map<String, String> headers = Map.of(
                "Accept", "application/json",
                "Origin", properties.getJustjoinit().getWebBaseUrl(),
                "Referer", properties.getJustjoinit().getWebBaseUrl() + "/"
        );

        int cursor = 0;
        for (int page = 1; page <= maxPages; page++) {
            if (page > 1) {
                httpClient.pauseBetweenPages();
            }

            String url = buildSearchUrl(keyword, location, seniorities, cursor);
            Optional<String> jsonOpt;
            try {
                jsonOpt = httpClient.fetchText(getSourceKey(), url, headers);
            } catch (ScrapeBlockedException ex) {
                if (results.isEmpty()) {
                    throw ex;
                }
                log.warn("[JustJoinIT] Blocked/rate-limited on page {} (HTTP {}): {}. Returning {} partial jobs.",
                        page, ex.getStatusCode(), ex.getMessage(), results.size());
                break;
            }

            if (jsonOpt.isEmpty() || jsonOpt.get().isBlank()) {
                break;
            }

            ParsePageResult pageResult = parseOffersJson(
                    jsonOpt.get(), location, seniorities, cutoff, dedup, onJobScraped);
            results.addAll(pageResult.postings());

            // stop paging once results cross the freshness cutoff (api is sorted newest-first)
            int nextCursor = resolveNextCursor(jsonOpt.get(), cursor);
            if (pageResult.hitFreshnessCutoff() || nextCursor < 0) {
                break;
            }
            cursor = nextCursor;
        }

        return results;
    }

    /**
     * Builds the JustJoinIT candidate-api search URL with cursor offset, keyword, city, and experience filters.
     */
    String buildSearchUrl(String keyword, String location, Set<SeniorityLevel> seniorities, int fromCursor) {
        String baseUrl = properties.getJustjoinit().getBaseUrl();
        StringBuilder sb = new StringBuilder(baseUrl)
                .append("?from=").append(Math.max(0, fromCursor))
                .append("&itemsCount=").append(PAGE_SIZE)
                .append("&sortBy=newest");

        if (keyword != null && !keyword.isBlank()) {
            sb.append("&keywords=").append(URLEncoder.encode(keyword.trim(), StandardCharsets.UTF_8));
        }

        if (location != null && !location.isBlank()
                && !location.equalsIgnoreCase("Poland")
                && !location.equalsIgnoreCase("Polska")) {
            sb.append("&city=").append(URLEncoder.encode(location.trim(), StandardCharsets.UTF_8));
        }

        for (String level : mapExperienceLevels(seniorities)) {
            sb.append("&experienceLevels=").append(URLEncoder.encode(level, StandardCharsets.UTF_8));
        }

        return sb.toString();
    }

    Set<String> mapExperienceLevels(Set<SeniorityLevel> seniorities) {
        Set<String> mapped = new LinkedHashSet<>();
        if (seniorities == null || seniorities.isEmpty()) {
            return mapped;
        }
        for (SeniorityLevel level : seniorities) {
            switch (level) {
                case INTERN, JUNIOR -> mapped.add("junior");
                case MID -> mapped.add("mid");
                case SENIOR -> mapped.add("senior");
                case LEAD -> mapped.add("c-level");
                case UNKNOWN -> {
                }
            }
        }
        return mapped;
    }

    /**
     * Parses a page of JustJoinIT offers JSON into {@link JobPosting} records, applying freshness,
     * seniority, and deduplication filters and streaming each valid offer to {@code onJobScraped}.
     */
    ParsePageResult parseOffersJson(
            String json,
            String fallbackLocation,
            Set<SeniorityLevel> requestedSeniorities,
            Instant cutoff,
            ScraperHtmlUtils.RunDedup dedup,
            Consumer<JobPosting> onJobScraped
    ) {
        List<JobPosting> parsed = new ArrayList<>();
        boolean hitCutoff = false;
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode itemsNode = root.isArray() ? root : root.path("data");
            if (!itemsNode.isArray()) {
                return new ParsePageResult(parsed, false);
            }

            String webBase = properties.getJustjoinit().getWebBaseUrl();
            for (JsonNode item : itemsNode) {
                String publishedRaw = firstNonBlank(item, "publishedAt", "published_at");
                Instant postedAt = ScraperHtmlUtils.parseTimestamp(publishedRaw);
                if (ScraperHtmlUtils.isOlderThanCutoff(postedAt, cutoff, publishedRaw.length() == 10)) {
                    hitCutoff = true;
                    continue;
                }

                String slug = firstNonBlank(item, "slug", "id");
                if (!dedup.markJobId(slug)) {
                    continue;
                }

                String title = firstNonBlank(item, "title", "name");
                String company = firstNonBlank(item, "companyName", "company_name");
                String city = firstNonBlank(item, "city", "location");
                if (city.isBlank()) {
                    city = fallbackLocation != null ? fallbackLocation : "Poland";
                }

                String expRaw = firstNonBlank(item, "experienceLevel", "experience_level");
                SeniorityLevel seniority = SeniorityLevel.parse(expRaw);
                if (seniority == SeniorityLevel.UNKNOWN) {
                    seniority = SeniorityLevel.inferFromTitle(title);
                }
                if (!seniority.matchesFilter(requestedSeniorities)) {
                    log.debug("[JustJoinIT] Skipping [{}] at [{}]: seniority {} not in {}",
                            title, company, seniority, requestedSeniorities);
                    continue;
                }

                if (!dedup.markCompanyTitle(company, title)) {
                    continue;
                }

                Set<String> structuredSkills = extractSkills(item);
                String description = ScraperHtmlUtils.extractCleanText(firstNonBlank(item, "body", "description"));
                String offerUrl = slug.startsWith("http")
                        ? slug
                        : webBase + "/job-offer/" + slug;

                if (title.isBlank() || (structuredSkills.isEmpty() && description.isBlank())) {
                    continue;
                }

                JobPosting posting = new JobPosting(
                        slug,
                        getSourceName(),
                        company,
                        title,
                        city,
                        offerUrl,
                        description,
                        seniority,
                        structuredSkills,
                        postedAt
                );
                parsed.add(posting);
                if (onJobScraped != null) {
                    onJobScraped.accept(posting);
                }
                log.info("[JustJoinIT] Scraped job [{}] at [{}] ({}, {} skills)",
                        title, company, seniority, structuredSkills.size());
            }
        } catch (Exception ex) {
            log.warn("[JustJoinIT] Failed to parse offers JSON: {}", ex.getMessage());
        }
        return new ParsePageResult(parsed, hitCutoff);
    }

    record ParsePageResult(List<JobPosting> postings, boolean hitFreshnessCutoff) {}

    private Set<String> extractSkills(JsonNode item) {
        Set<String> skills = new LinkedHashSet<>();
        for (String field : List.of("requiredSkills", "niceToHaveSkills", "skills")) {
            JsonNode node = item.path(field);
            if (!node.isArray()) {
                continue;
            }
            for (JsonNode entry : node) {
                if (entry.isString()) {
                    String val = entry.asString("").trim();
                    if (!val.isBlank()) {
                        skills.add(val);
                    }
                } else if (entry.isObject()) {
                    String name = firstNonBlank(entry, "name", "value", "label");
                    if (!name.isBlank()) {
                        skills.add(name);
                    }
                }
            }
        }
        return skills;
    }

    private int resolveNextCursor(String json, int currentCursor) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode meta = root.path("meta");
            if (meta.isObject()) {
                JsonNode next = meta.path("next");
                if (next.isObject()) {
                    JsonNode cursorNode = next.get("cursor");
                    if (cursorNode != null && cursorNode.isNumber()) {
                        int nextCursor = cursorNode.asInt(-1);
                        return nextCursor > currentCursor ? nextCursor : -1;
                    }
                    return -1;
                }
            }
            JsonNode items = root.isArray() ? root : root.path("data");
            return (items.isArray() && items.size() >= PAGE_SIZE) ? currentCursor + PAGE_SIZE : -1;
        } catch (Exception ex) {
            return -1;
        }
    }

    private String firstNonBlank(JsonNode node, String... fieldNames) {
        for (String field : fieldNames) {
            JsonNode child = node.get(field);
            if (child != null && !child.isNull()) {
                String value = child.asString("").trim();
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }
}
