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

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Scrapes NoFluffJobs' Polish search JSON API using query-string pagination ({@code &page=N}),
 * extracting structured skill tiles and falling back to posting detail fetches only when tiles are empty.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NoFluffJobsScraper implements JobScraperStrategy {

    private final ScraperHttpClient httpClient;
    private final RuntimeConfigService runtimeConfigService;
    private final ScraperProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    public String getSourceKey() {
        return "nofluffjobs";
    }

    @Override
    public String getSourceName() {
        return "NoFluffJobs";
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

        String baseUrl = properties.getNofluffjobs().getBaseUrl();
        String payload = buildSearchPayload(keyword, location, seniorities);
        Map<String, String> headers = Map.of(
                "Origin", baseUrl,
                "Referer", baseUrl + "/pl"
        );

        for (int page = 1; page <= maxPages; page++) {
            if (page > 1) {
                httpClient.pauseBetweenPages();
            }

            // nofluffjobs ignores page numbers in the json body, so page must live in the query string
            String searchUrl = baseUrl
                    + "/api/search/posting?salaryCurrency=PLN&salaryPeriod=month&region=pl&language=pl&page=" + page;
            Optional<String> responseOpt;
            try {
                responseOpt = httpClient.postJson(getSourceKey(), searchUrl, payload, headers);
            } catch (ScrapeBlockedException ex) {
                if (results.isEmpty()) {
                    throw ex;
                }
                log.warn("[NoFluffJobs] Blocked/rate-limited on page {} (HTTP {}): {}. Returning {} partial jobs.",
                        page, ex.getStatusCode(), ex.getMessage(), results.size());
                break;
            }

            if (responseOpt.isEmpty() || responseOpt.get().isBlank()) {
                break;
            }

            ParseBatch batch = parseSearchResponse(
                    responseOpt.get(), location, seniorities, cutoff, dedup, baseUrl, onJobScraped);
            results.addAll(batch.postings());

            if (batch.totalReturnedOnPage() == 0 || page >= batch.totalPages()) {
                break;
            }
        }

        return results;
    }

    /**
     * Serializes the NoFluffJobs {@code criteriaSearch} POST payload for keyword, seniority, and location.
     */
    String buildSearchPayload(String keyword, String location, Set<SeniorityLevel> seniorities) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        if (keyword != null && !keyword.isBlank()) {
            criteria.put("keyword", List.of(keyword.trim()));
        }

        List<String> mappedSeniorities = mapSeniorities(seniorities);
        if (!mappedSeniorities.isEmpty()) {
            criteria.put("seniority", mappedSeniorities);
        }

        if (location != null && !location.isBlank()
                && !location.equalsIgnoreCase("Poland")
                && !location.equalsIgnoreCase("Polska")) {
            criteria.put("city", List.of(location.trim().toLowerCase(Locale.ROOT)));
        } else {
            criteria.put("country", List.of("Poland"));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("criteriaSearch", criteria);
        return objectMapper.writeValueAsString(body);
    }

    List<String> mapSeniorities(Set<SeniorityLevel> seniorities) {
        Set<String> mapped = new LinkedHashSet<>();
        if (seniorities == null || seniorities.isEmpty()) {
            return List.of();
        }
        for (SeniorityLevel level : seniorities) {
            switch (level) {
                case INTERN -> mapped.add("trainee");
                case JUNIOR -> mapped.add("junior");
                case MID -> mapped.add("mid");
                case SENIOR -> mapped.add("senior");
                case LEAD -> mapped.add("expert");
                case UNKNOWN -> {
                }
            }
        }
        return List.copyOf(mapped);
    }

    /**
     * Parses a page of NoFluffJobs search results, filtering stale/duplicate/mismatched postings
     * and streaming each accepted posting to {@code onJobScraped}.
     */
    ParseBatch parseSearchResponse(
            String json,
            String fallbackLocation,
            Set<SeniorityLevel> requestedSeniorities,
            Instant cutoff,
            ScraperHtmlUtils.RunDedup dedup,
            String baseUrl,
            Consumer<JobPosting> onJobScraped
    ) {
        List<JobPosting> parsed = new ArrayList<>();
        int totalReturned = 0;
        int totalPages = 1;
        try {
            JsonNode root = objectMapper.readTree(json);
            totalPages = Math.max(1, root.path("totalPages").asInt(1));
            JsonNode postings = root.path("postings");
            if (!postings.isArray()) {
                return new ParseBatch(parsed, 0, totalPages);
            }
            totalReturned = postings.size();

            for (JsonNode item : postings) {
                Instant postedAt = extractPostedTimestamp(item);
                if (ScraperHtmlUtils.isOlderThanCutoff(postedAt, cutoff, false)) {
                    continue;
                }

                String id = item.path("id").asString("").trim();
                if (!dedup.markJobId(id)) {
                    continue;
                }

                String title = item.path("title").asString("").trim();
                String company = item.path("name").asString("").trim();
                String slug = item.path("url").asString("").trim();
                String offerUrl = slug.isBlank() ? "" : baseUrl + "/pl/job/" + slug;
                String jobLocation = extractLocation(item, fallbackLocation);
                SeniorityLevel seniority = extractSeniority(item, title);
                if (!seniority.matchesFilter(requestedSeniorities)) {
                    log.debug("[NoFluffJobs] Skipping [{}] at [{}]: seniority {} not in {}",
                            title, company, seniority, requestedSeniorities);
                    continue;
                }

                if (!dedup.markCompanyTitle(company, title)) {
                    continue;
                }

                Set<String> structuredSkills = extractTilesSkills(item);

                String description = "";
                if (structuredSkills.isEmpty()) {
                    description = fetchDetailDescription(id, baseUrl, structuredSkills);
                }

                if (title.isBlank() || (structuredSkills.isEmpty() && description.isBlank())) {
                    continue;
                }

                JobPosting posting = new JobPosting(
                        id,
                        getSourceName(),
                        company,
                        title,
                        jobLocation,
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
                log.info("[NoFluffJobs] Scraped job [{}] at [{}] ({}, {} skills)",
                        title, company, seniority, structuredSkills.size());
            }
        } catch (ScrapeBlockedException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("[NoFluffJobs] Failed to parse search response JSON: {}", ex.getMessage());
        }
        return new ParseBatch(parsed, totalReturned, totalPages);
    }

    private Instant extractPostedTimestamp(JsonNode item) {
        for (String field : List.of("renewed", "posted", "createdAt")) {
            JsonNode node = item.get(field);
            if (node != null && !node.isNull()) {
                if (node.isNumber()) {
                    long val = node.asLong(0L);
                    if (val > 0) {
                        return val > 10_000_000_000L
                                ? Instant.ofEpochMilli(val)
                                : Instant.ofEpochSecond(val);
                    }
                } else {
                    Instant ts = ScraperHtmlUtils.parseTimestamp(node.asString(""));
                    if (ts != null) {
                        return ts;
                    }
                }
            }
        }
        return null;
    }

    private String fetchDetailDescription(String postingId, String baseUrl, Set<String> structuredSkillsOut) {
        String detailUrl = baseUrl + "/api/posting/" + postingId;
        Optional<String> detailOpt = httpClient.fetchText(getSourceKey(), detailUrl, Map.of("Accept", "application/json"));
        if (detailOpt.isEmpty()) {
            return "";
        }
        try {
            JsonNode detail = objectMapper.readTree(detailOpt.get());
            JsonNode reqs = detail.path("requirements");
            for (String key : List.of("musts", "nices")) {
                JsonNode arr = reqs.path(key);
                if (arr.isArray()) {
                    for (JsonNode entry : arr) {
                        String val = entry.path("value").asString("").trim();
                        if (!val.isBlank()) {
                            structuredSkillsOut.add(val);
                        }
                    }
                }
            }
            String descHtml = detail.path("details").path("description").asString("");
            return ScraperHtmlUtils.extractCleanText(descHtml);
        } catch (Exception ex) {
            log.debug("[NoFluffJobs] Could not parse posting detail {}: {}", postingId, ex.getMessage());
            return "";
        }
    }

    private Set<String> extractTilesSkills(JsonNode item) {
        Set<String> skills = new LinkedHashSet<>();
        JsonNode values = item.path("tiles").path("values");
        if (values.isArray()) {
            for (JsonNode tile : values) {
                String type = tile.path("type").asString("").toLowerCase(Locale.ROOT);
                String val = tile.path("value").asString("").trim();
                if (val.isBlank()) {
                    continue;
                }
                if (type.isBlank() || type.equals("requirement") || type.equals("technology") || type.equals("skill")) {
                    skills.add(val);
                }
            }
        }
        String technology = item.path("technology").asString("").trim();
        if (!technology.isBlank()) {
            skills.add(technology);
        }
        return skills;
    }

    private SeniorityLevel extractSeniority(JsonNode item, String title) {
        JsonNode seniorityNode = item.path("seniority");
        if (seniorityNode.isArray() && !seniorityNode.isEmpty()) {
            for (JsonNode s : seniorityNode) {
                SeniorityLevel parsed = SeniorityLevel.parse(s.asString(""));
                if (parsed != SeniorityLevel.UNKNOWN) {
                    return parsed;
                }
            }
        } else if (seniorityNode.isString()) {
            SeniorityLevel parsed = SeniorityLevel.parse(seniorityNode.asString(""));
            if (parsed != SeniorityLevel.UNKNOWN) {
                return parsed;
            }
        }
        return SeniorityLevel.inferFromTitle(title);
    }

    private String extractLocation(JsonNode item, String fallbackLocation) {
        JsonNode places = item.path("location").path("places");
        if (places.isArray() && !places.isEmpty()) {
            for (JsonNode place : places) {
                String city = place.path("city").asString("").trim();
                if (!city.isBlank()) {
                    return city;
                }
            }
        }
        if (item.path("fullyRemote").asBoolean(false)) {
            return "Remote (Poland)";
        }
        return fallbackLocation != null && !fallbackLocation.isBlank() ? fallbackLocation : "Poland";
    }

    record ParseBatch(List<JobPosting> postings, int totalReturnedOnPage, int totalPages) {}
}
