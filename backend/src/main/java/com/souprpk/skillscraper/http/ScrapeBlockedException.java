package com.souprpk.skillscraper.http;

import lombok.Getter;

/**
 * Signals that an upstream job board rejected or rate-limited requests (e.g. HTTP 403/429/999
 * or anti-bot/auth wall) so the orchestrator can stop hammering that source for the current run.
 */
@Getter
public class ScrapeBlockedException extends RuntimeException {
    private final String source;
    private final int statusCode;

    public ScrapeBlockedException(String source, int statusCode, String message) {
        super(message);
        this.source = source;
        this.statusCode = statusCode;
    }
}
