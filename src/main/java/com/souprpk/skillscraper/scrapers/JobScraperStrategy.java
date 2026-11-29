package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.graph.JobPosting;

import java.util.List;

public interface JobScraperStrategy {
    String getSourceName();
    List<JobPosting> scrapeJobs(String keyword, String location);
}
