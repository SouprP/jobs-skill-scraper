package com.souprpk.skillscraper.config;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Normalized seniority levels across Polish and English job boards, with title inference
 * and LinkedIn search query augmentation helpers.
 */
public enum SeniorityLevel {
    INTERN,
    JUNIOR,
    MID,
    SENIOR,
    LEAD,
    UNKNOWN;

    /**
     * Parses a structured seniority label from job-board APIs (EN and PL aliases).
     *
     * @param raw raw seniority string
     * @return matched level, or {@link #UNKNOWN} if unrecognized
     */
    public static SeniorityLevel parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "INTERN", "INTERNSHIP", "TRAINEE", "STAZ", "STAZYSTA", "STAŻ", "STAŻYSTA", "PRAKTYKANT", "PRAKTYKI" -> INTERN;
            case "JUNIOR", "ENTRY", "ENTRY_LEVEL", "ENTRY LEVEL", "GRADUATE", "MLODSZY", "MŁODSZY", "ABSOLWENT" -> JUNIOR;
            case "MID", "REGULAR", "ASSOCIATE", "INTERMEDIATE", "MEDIOR" -> MID;
            case "SENIOR", "STARSZY", "EXPERT", "EKSPERT", "STAFF", "MID-SENIOR LEVEL", "MID_SENIOR" -> SENIOR;
            case "LEAD", "PRINCIPAL", "ARCHITECT", "ARCHITEKT", "MANAGER", "C_LEVEL", "C-LEVEL", "DIRECTOR", "EXECUTIVE", "HEAD" -> LEAD;
            default -> {
                try {
                    yield SeniorityLevel.valueOf(normalized);
                } catch (IllegalArgumentException ex) {
                    yield UNKNOWN;
                }
            }
        };
    }

    /**
     * Parses LinkedIn's detail-page "Seniority level" criteria text (English or Polish).
     *
     * @param raw criteria text extracted from the job detail page
     * @return matched level, or {@link #UNKNOWN}
     */
    public static SeniorityLevel parseLinkedInCriteria(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("intern") || lower.contains("staż") || lower.contains("praktyk")) {
            return INTERN;
        }
        if (lower.contains("entry") || lower.contains("początkuj") || lower.contains("junior")) {
            return JUNIOR;
        }
        if (lower.contains("mid-senior") || lower.contains("średni") || lower.contains("senior")) {
            return SENIOR;
        }
        if (lower.contains("associate") || lower.contains("specjalista")) {
            return MID;
        }
        if (lower.contains("director") || lower.contains("executive") || lower.contains("dyrektor")
                || lower.contains("kierown")) {
            return LEAD;
        }
        return UNKNOWN;
    }

    /**
     * Infers seniority from a job title using Polish and English role keywords.
     *
     * @param title job title
     * @return inferred level, or {@link #UNKNOWN} when the title has no seniority markers
     */
    public static SeniorityLevel inferFromTitle(String title) {
        if (title == null || title.isBlank()) {
            return UNKNOWN;
        }
        String lower = title.toLowerCase(Locale.ROOT);
        if (lower.contains("intern") || lower.contains("staż") || lower.contains("staz")
                || lower.contains("praktyk") || lower.contains("trainee")) {
            return INTERN;
        }
        if (lower.contains("junior") || lower.contains("graduate") || lower.contains("młodszy")
                || lower.contains("mlodszy") || lower.contains("entry") || lower.contains("absolwent")) {
            return JUNIOR;
        }
        // check lead/architect before senior so titles like "senior tech lead" resolve to lead
        if (lower.contains("lead") || lower.contains("principal") || lower.contains("architect")
                || lower.contains("architekt") || lower.contains("staff") || lower.contains("head of")
                || lower.contains("manager") || lower.contains("director")) {
            return LEAD;
        }
        if (lower.contains("senior") || lower.contains("starszy") || lower.contains("sr.")
                || lower.contains("sr ") || lower.contains("expert") || lower.contains("ekspert")) {
            return SENIOR;
        }
        if (lower.contains("mid") || lower.contains("regular") || lower.contains("medior")) {
            return MID;
        }
        return UNKNOWN;
    }

    /**
     * Checks whether this seniority should be kept for the requested filter set.
     * {@link #UNKNOWN} is kept so generic titles (e.g. "Software Engineer") are not dropped prematurely.
     *
     * @param allowed target seniority levels; empty or {@code null} allows everything
     * @return {@code true} if the posting should be kept
     */
    public boolean matchesFilter(Set<SeniorityLevel> allowed) {
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        // keep unknown titles so detail-page checks or descriptions still have a chance to classify them
        return this == UNKNOWN || allowed.contains(this);
    }

    /**
     * Builds a boolean OR search clause (e.g. {@code "(intern OR junior OR graduate)"})
     * for search engines like LinkedIn whose experience-level filters are loose.
     *
     * @param seniorities requested seniority levels
     * @return parenthesized OR clause, or empty string when all/no levels are selected
     */
    public static String buildSearchClause(Set<SeniorityLevel> seniorities) {
        if (seniorities == null || seniorities.isEmpty()) {
            return "";
        }
        Set<SeniorityLevel> concrete = new LinkedHashSet<>(seniorities);
        concrete.remove(UNKNOWN);
        if (concrete.isEmpty() || concrete.size() >= 5) {
            return "";
        }
        Set<String> terms = new LinkedHashSet<>();
        if (concrete.contains(INTERN)) {
            terms.add("intern");
            terms.add("stażysta");
            terms.add("praktykant");
        }
        if (concrete.contains(JUNIOR)) {
            terms.add("junior");
            terms.add("graduate");
        }
        if (concrete.contains(MID)) {
            terms.add("mid");
            terms.add("regular");
        }
        if (concrete.contains(SENIOR)) {
            terms.add("senior");
        }
        if (concrete.contains(LEAD)) {
            terms.add("lead");
            terms.add("principal");
        }
        return terms.isEmpty() ? "" : "(" + String.join(" OR ", terms) + ")";
    }

    /**
     * Appends a seniority OR clause to a keyword unless the keyword already contains a seniority term.
     *
     * @param keyword     base search keyword
     * @param seniorities target seniority filter
     * @return augmented query string
     */
    public static String augmentKeywordWithSeniority(String keyword, Set<SeniorityLevel> seniorities) {
        String base = keyword != null ? keyword.trim() : "";
        String clause = buildSearchClause(seniorities);
        if (clause.isBlank()) {
            return base;
        }
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.contains("intern") || lower.contains("junior") || lower.contains("senior")
                || lower.contains("lead") || lower.contains("staż") || lower.contains("praktyk")
                || lower.contains("graduate")) {
            return base;
        }
        return base.isBlank() ? clause : base + " " + clause;
    }
}
