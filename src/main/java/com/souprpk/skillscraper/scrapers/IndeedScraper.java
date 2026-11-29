package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.graph.JobPosting;

import java.util.List;

public class IndeedScraper implements JobScraperStrategy {
    @Override
    public String getSourceName() {
        return "Indeed";
    }

    @Override
    public List<JobPosting> scrapeJobs(String keyword, String location) {
        return List.of();
    }
}
