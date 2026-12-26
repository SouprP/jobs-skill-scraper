package com.souprpk.skillscraper.scrapers;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Shared HTML text cleanup, timestamp parsing, freshness filtering, and per-run deduplication helpers
 * used across all job-board scrapers.
 */
final class ScraperHtmlUtils {

    private ScraperHtmlUtils() {}

    /**
     * Strips HTML tags from a fragment while preserving word boundaries across block elements.
     *
     * @param html raw HTML snippet
     * @return normalized plain text
     */
    static String extractCleanText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document doc = Jsoup.parseBodyFragment(html);
        return extractCleanText(doc.body());
    }

    /**
     * Clones a Jsoup element and inserts spaces around line breaks and block elements
     * so adjacent list items don't glue words together (e.g. {@code "JavaDocker"}).
     *
     * @param element Jsoup DOM node
     * @return whitespace-normalized text
     */
    static String extractCleanText(Element element) {
        if (element == null) {
            return "";
        }
        Element clone = element.clone();
        // add spacing around block tags so bullet lists don't collapse into a single word
        clone.select("br").append("\\n");
        clone.select("p, li, div, tr, h1, h2, h3, h4, h5, h6").append(" ");
        return clone.text().replace("\\n", " ").replaceAll("\\s+", " ").trim();
    }

    /**
     * Computes the earliest acceptable posting timestamp for {@code hoursOld}, or {@code null} when unlimited.
     *
     * @param hoursOld maximum posting age in hours ({@code <= 0} disables freshness cutoff)
     * @return cutoff instant, or {@code null}
     */
    static Instant computeFreshnessCutoff(int hoursOld) {
        if (hoursOld <= 0) {
            return null;
        }
        return Instant.now().minus(Duration.ofHours(hoursOld));
    }

    /**
     * Parses ISO-8601 instants, offset datetimes, {@code YYYY-MM-DD} dates, and epoch seconds/millis.
     *
     * @param raw timestamp text from a job board
     * @return parsed {@link Instant}, or {@code null} if unrecognized
     */
    static Instant parseTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            return Instant.parse(trimmed);
        } catch (Exception ignored) {
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (Exception ignored) {
        }
        try {
            // date-only values like "2026-12-24" are stored as start-of-day utc
            return LocalDate.parse(trimmed).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (Exception ignored) {
        }
        try {
            long num = Long.parseLong(trimmed);
            return num > 10_000_000_000L ? Instant.ofEpochMilli(num) : Instant.ofEpochSecond(num);
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Checks whether a posting timestamp falls before the configured freshness cutoff.
     *
     * @param postedAt posting timestamp
     * @param cutoff   freshness cutoff instant
     * @param dateOnly {@code true} when the source only provided a calendar date (gives 24h end-of-day grace)
     * @return {@code true} if the posting is too old
     */
    static boolean isOlderThanCutoff(Instant postedAt, Instant cutoff, boolean dateOnly) {
        if (postedAt == null || cutoff == null) {
            return false;
        }
        if (dateOnly) {
            // treat date-only timestamps as valid through the end of that utc day
            Instant endOfDay = postedAt.plus(Duration.ofHours(24));
            return endOfDay.isBefore(cutoff);
        }
        return postedAt.isBefore(cutoff);
    }

    /**
     * Tracks already-seen job IDs and {@code (company, title)} pairs within a single scrape call
     * before delegating to external Redis/Neo4j dedup predicates.
     */
    static final class RunDedup {
        private final Set<String> seenIds = new LinkedHashSet<>();
        private final Set<String> seenCompanyTitles = new LinkedHashSet<>();
        private final Predicate<String> externalSeenId;
        private final BiPredicate<String, String> externalSeenCompanyTitle;

        RunDedup(Predicate<String> externalSeenId, BiPredicate<String, String> externalSeenCompanyTitle) {
            this.externalSeenId = externalSeenId;
            this.externalSeenCompanyTitle = externalSeenCompanyTitle;
        }

        /**
         * Returns {@code true} if {@code jobId} has not been seen in this run or in external storage.
         */
        boolean markJobId(String jobId) {
            // short-circuit on seenIds so intra-run duplicates don't double-count external dedup stats
            return jobId != null && !jobId.isBlank()
                    && seenIds.add(jobId)
                    && (externalSeenId == null || !externalSeenId.test(jobId));
        }

        /**
         * Returns {@code true} if {@code (company, title)} has not been seen in this run or in external storage.
         */
        boolean markCompanyTitle(String company, String title) {
            String key = ((company != null ? company : "") + ":" + (title != null ? title : ""))
                    .toLowerCase(Locale.ROOT);
            return seenCompanyTitles.add(key)
                    && (externalSeenCompanyTitle == null || !externalSeenCompanyTitle.test(company, title));
        }
    }
}
