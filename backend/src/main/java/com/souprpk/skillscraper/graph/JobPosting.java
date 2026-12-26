package com.souprpk.skillscraper.graph;

import com.souprpk.skillscraper.config.SeniorityLevel;

import java.time.Instant;
import java.util.Set;

/**
 * Immutable scraped job posting normalized across all job boards before skill extraction and Neo4j persistence.
 */
public record JobPosting(
        String jobId,
        String source,
        String company,
        String title,
        String location,
        String url,
        String descHtml,
        SeniorityLevel seniority,
        Set<String> structuredSkills,
        Instant postedAt
) {
    public JobPosting {
        seniority = seniority != null ? seniority : SeniorityLevel.UNKNOWN;
        structuredSkills = structuredSkills != null ? Set.copyOf(structuredSkills) : Set.of();
        company = company != null ? company : "";
        title = title != null ? title : "";
        location = location != null ? location : "";
        url = url != null ? url : "";
        descHtml = descHtml != null ? descHtml : "";
    }
}
