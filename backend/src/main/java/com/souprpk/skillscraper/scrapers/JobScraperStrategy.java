package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;

import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Strategy contract implemented by each job-board scraper (LinkedIn, JustJoinIT, NoFluffJobs).
 */
public interface JobScraperStrategy {

    /**
     * Returns the lowercase unique key used in config, API params, and Redis keys (e.g. {@code "linkedin"}).
     */
    String getSourceKey();

    /**
     * Returns the human-readable board name stored in Neo4j (e.g. {@code "LinkedIn"}).
     */
    String getSourceName();

    /**
     * Scrapes job postings matching the given search parameters, skipping duplicates via the supplied
     * predicates and streaming each scraped posting to {@code onJobScraped} as soon as it is parsed.
     *
     * @param keyword                 search keyword
     * @param location                target location (e.g. {@code "Poland"})
     * @param seniorities             target seniority levels
     * @param alreadySeenJobId        pre-fetch external-id dedup check
     * @param alreadySeenCompanyTitle pre-fetch {@code (company, title)} dedup check
     * @param onJobScraped            optional streaming callback invoked per parsed posting
     * @return all postings scraped during this call
     */
    List<JobPosting> scrapeJobs(
            String keyword,
            String location,
            Set<SeniorityLevel> seniorities,
            Predicate<String> alreadySeenJobId,
            BiPredicate<String, String> alreadySeenCompanyTitle,
            Consumer<JobPosting> onJobScraped
    );

    default List<JobPosting> scrapeJobs(
            String keyword,
            String location,
            Set<SeniorityLevel> seniorities,
            Predicate<String> alreadySeenJobId,
            BiPredicate<String, String> alreadySeenCompanyTitle
    ) {
        return scrapeJobs(keyword, location, seniorities, alreadySeenJobId, alreadySeenCompanyTitle, null);
    }

    default List<JobPosting> scrapeJobs(
            String keyword,
            String location,
            Set<SeniorityLevel> seniorities,
            Predicate<String> alreadySeenJobId
    ) {
        return scrapeJobs(keyword, location, seniorities, alreadySeenJobId, (company, title) -> false, null);
    }
}
