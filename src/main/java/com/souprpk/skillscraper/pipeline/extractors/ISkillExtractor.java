package com.souprpk.skillscraper.pipeline.extractors;

import java.util.Set;

public interface ISkillExtractor {
    Set<String> extractSkills(String jobTitle, String jobDescription);
}
