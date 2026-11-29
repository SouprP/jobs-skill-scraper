package com.souprpk.skillscraper.graph;

public record JobPosting (
        String jobId,
        String source,
        String company,
        String title,
        String location,
        String url,
        String descHtml
) {};
