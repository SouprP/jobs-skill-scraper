package com.souprpk.skillscraper.pipeline;

/**
 * Skill extraction backend mode: deterministic {@link #REGEX} catalog matching
 * or OpenAI-compatible {@link #AI} extraction with automatic regex fallback.
 */
public enum ExtractorMode {
    REGEX,
    AI
}
