package com.souprpk.skillscraper.pipeline.extractors;

import org.springframework.stereotype.Component;

import java.util.Set;

// @Service
// @ConditionalOnProperty(name = "scraper.skill-extractor", havingValue = "ai")
@Component
public class AiSkillExtractor implements ISkillExtractor{
    @Override
    public Set<String> extractSkills(String jobTitle, String jobDescription) {
        return Set.of();
    }
}
