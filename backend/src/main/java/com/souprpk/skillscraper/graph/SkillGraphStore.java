package com.souprpk.skillscraper.graph;

import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.pipeline.SkillCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.neo4j.driver.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single Neo4j persistence and query gateway backed directly by {@link Neo4jClient}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillGraphStore {

    private static final int DEFAULT_MAX_EDGES = 10_000;

    private final Neo4jClient neo4jClient;
    private final SkillCatalog skillCatalog;

    /**
     * Creates Neo4j uniqueness constraints on startup so fresh databases have indexes ready
     * and don't log unrecognized-label warnings on initial dedup lookups.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureSchema() {
        List<String> statements = List.of(
                "CREATE CONSTRAINT job_hash_unique IF NOT EXISTS FOR (j:Job) REQUIRE j.hashId IS UNIQUE",
                "CREATE CONSTRAINT skill_id_unique IF NOT EXISTS FOR (s:Skill) REQUIRE s.id IS UNIQUE",
                "CREATE CONSTRAINT company_name_unique IF NOT EXISTS FOR (c:Company) REQUIRE c.name IS UNIQUE"
        );
        for (String cypher : statements) {
            try {
                neo4jClient.query(cypher).run();
            } catch (Exception ex) {
                log.warn("Could not ensure Neo4j constraint ({}): {}", cypher, ex.getMessage());
            }
        }
    }

    /**
     * Checks whether a {@code :Job} node with the given MD5 content hash already exists in Neo4j.
     *
     * @param jobHash MD5 content hash
     * @return {@code true} if the job exists
     */
    public boolean existsByHashId(String jobHash) {
        if (jobHash == null || jobHash.isBlank()) {
            return false;
        }
        return neo4jClient.query("MATCH (j:Job {hashId: $jobHash}) RETURN count(j) > 0 AS exists")
                .bind(jobHash).to("jobHash")
                .fetchAs(Boolean.class)
                .mappedBy((ts, record) -> record.get("exists").asBoolean(false))
                .one()
                .orElse(false);
    }

    /**
     * Idempotently upserts a {@code :Job}, its {@code :Company}, its required {@code :Skill} nodes,
     * and pairwise {@code :CO_OCCURS_WITH} edge weights. Skill counts and edge weights are incremented
     * only when the job node is newly created (guarded via {@code j._isNew}).
     *
     * @return {@code true} if the job was newly inserted, {@code false} if it already existed
     */
    public boolean upsertJobWithSkills(
            String jobHash,
            String company,
            String title,
            String location,
            String url,
            String source,
            String seniority,
            String postedAt,
            Set<String> skills,
            String externalId
    ) {
        String cypher = """
                MERGE (c:Company {name: $company})
                MERGE (j:Job {hashId: $jobHash})
                ON CREATE SET
                    j.title = $title,
                    j.location = $location,
                    j.url = $url,
                    j.source = $source,
                    j.seniority = $seniority,
                    j.externalId = $externalId,
                    j.postedAt = CASE WHEN $postedAt IS NOT NULL THEN datetime($postedAt) ELSE null END,
                    j.scrapedAt = datetime(),
                    j._isNew = true
                ON MATCH SET
                    j._isNew = false
                MERGE (c)-[:POSTED]->(j)

                WITH j, j._isNew AS isNew
                REMOVE j._isNew

                CALL (j, isNew) {
                    WITH j WHERE isNew = true
                    UNWIND $skills AS skillId
                    MERGE (s:Skill {id: skillId})
                    ON CREATE SET s.jobCount = 1
                    ON MATCH SET s.jobCount = coalesce(s.jobCount, 0) + 1
                    MERGE (j)-[:REQUIRES]->(s)

                    WITH collect(s) AS jobSkills
                    UNWIND jobSkills AS s1
                    UNWIND jobSkills AS s2
                    WITH s1, s2 WHERE s1.id < s2.id
                    MERGE (s1)-[r:CO_OCCURS_WITH]-(s2)
                    ON CREATE SET r.weight = 1
                    ON MATCH SET r.weight = coalesce(r.weight, 0) + 1
                    RETURN count(*) AS pairs
                }
                RETURN isNew
                """;

        Map<String, Object> params = new HashMap<>();
        params.put("jobHash", jobHash);
        params.put("company", company);
        params.put("title", title);
        params.put("location", location);
        params.put("url", url);
        params.put("source", source);
        params.put("seniority", seniority);
        params.put("externalId", externalId);
        params.put("postedAt", postedAt);
        params.put("skills", List.copyOf(skills));

        return neo4jClient.query(cypher)
                .bindAll(params)
                .fetchAs(Boolean.class)
                .mappedBy((ts, record) -> record.get("isNew").asBoolean(false))
                .one()
                .orElse(false);
    }

    /**
     * Deletes specific jobs by {@code hashId} and reconciles skill counts, co-occurrence weights,
     * and orphaned company/skill nodes.
     *
     * @param hashIds list of job hash IDs to delete
     * @return deleted job references so callers can clear matching Redis dedup keys
     */
    public List<DeletedJobRef> deleteJobsByHashIds(List<String> hashIds) {
        if (hashIds == null || hashIds.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = hashIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (cleaned.isEmpty()) {
            return List.of();
        }

        String cypher = """
                MATCH (j:Job)
                WHERE j.hashId IN $hashIds
                WITH j, j.hashId AS hashId, coalesce(j.externalId, '') AS externalId,
                     coalesce(j.source, '') AS source, coalesce(j.url, '') AS url
                DETACH DELETE j
                RETURN hashId, externalId, source, url
                """;

        List<DeletedJobRef> deleted = List.copyOf(neo4jClient.query(cypher)
                .bind(cleaned).to("hashIds")
                .fetchAs(DeletedJobRef.class)
                .mappedBy((ts, record) -> new DeletedJobRef(
                        record.get("hashId").asString(""),
                        record.get("externalId").asString(""),
                        record.get("source").asString(""),
                        record.get("url").asString("")
                ))
                .all());

        if (!deleted.isEmpty()) {
            reconcileGraphAfterDeletion();
        }
        return deleted;
    }

    /**
     * Deletes all jobs belonging to a single job board and reconciles the remaining graph.
     *
     * @param source job board name (case-insensitive, e.g. {@code "LinkedIn"})
     * @return deleted job references for Redis dedup cleanup
     */
    public List<DeletedJobRef> deleteJobsBySource(String source) {
        if (source == null || source.isBlank()) {
            return List.of();
        }

        String cypher = """
                MATCH (j:Job)
                WHERE toLower(j.source) = toLower($source)
                WITH j, j.hashId AS hashId, coalesce(j.externalId, '') AS externalId,
                     coalesce(j.source, '') AS source, coalesce(j.url, '') AS url
                DETACH DELETE j
                RETURN hashId, externalId, source, url
                """;

        List<DeletedJobRef> deleted = List.copyOf(neo4jClient.query(cypher)
                .bind(source.trim()).to("source")
                .fetchAs(DeletedJobRef.class)
                .mappedBy((ts, record) -> new DeletedJobRef(
                        record.get("hashId").asString(""),
                        record.get("externalId").asString(""),
                        record.get("source").asString(""),
                        record.get("url").asString("")
                ))
                .all());

        if (!deleted.isEmpty()) {
            reconcileGraphAfterDeletion();
        }
        return deleted;
    }

    /**
     * Wipes all nodes and relationships from Neo4j and returns the number of deleted job nodes.
     */
    public long purgeAllGraphData() {
        long existingJobs = neo4jClient.query("MATCH (j:Job) RETURN count(j) AS cnt")
                .fetchAs(Long.class)
                .mappedBy((ts, record) -> record.get("cnt").asLong(0L))
                .one()
                .orElse(0L);
        neo4jClient.query("MATCH (n) DETACH DELETE n").run();
        return existingJobs;
    }

    /**
     * Recomputes {@code Skill.jobCount} and {@code CO_OCCURS_WITH.weight} from surviving {@code :Job} nodes
     * and prunes companies or skills that no longer have any jobs attached.
     */
    private void reconcileGraphAfterDeletion() {
        // drop orphaned companies and skills first, then rebuild counts and co-occurrence weights from scratch
        neo4jClient.query("MATCH (c:Company) WHERE NOT (c)-[:POSTED]->(:Job) DETACH DELETE c").run();
        neo4jClient.query("MATCH (s:Skill) WHERE NOT (:Job)-[:REQUIRES]->(s) DETACH DELETE s").run();
        neo4jClient.query("""
                MATCH (s:Skill)
                OPTIONAL MATCH (j:Job)-[:REQUIRES]->(s)
                WITH s, count(DISTINCT j) AS cnt
                SET s.jobCount = cnt
                """).run();
        neo4jClient.query("MATCH ()-[r:CO_OCCURS_WITH]-() DELETE r").run();
        neo4jClient.query("""
                MATCH (s1:Skill)<-[:REQUIRES]-(j:Job)-[:REQUIRES]->(s2:Skill)
                WHERE s1.id < s2.id
                WITH s1, s2, count(DISTINCT j) AS w
                MERGE (s1)-[r:CO_OCCURS_WITH]-(s2)
                SET r.weight = w
                """).run();
    }

    /**
     * Computes exact aggregate counts (total jobs, unique skills, companies, and per-source breakdown)
     * for the optional seniority, source, and freshness filters.
     */
    public GraphStatsView getGraphStats(String seniority, String source, Integer hoursOld) {
        String normSeniority = normalizeSeniority(seniority);
        String normSource = normalizeOptional(source);
        String cutoffIso = computeCutoffIso(hoursOld);

        Map<String, Object> params = new HashMap<>();
        params.put("seniority", normSeniority);
        params.put("source", normSource);
        params.put("cutoff", cutoffIso);

        String bySourceCypher = """
                MATCH (j:Job)
                WHERE ($seniority IS NULL OR j.seniority = $seniority)
                  AND ($source IS NULL OR toLower(j.source) = toLower($source))
                  AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                RETURN coalesce(j.source, 'Unknown') AS source, count(j) AS cnt
                ORDER BY cnt DESC, source ASC
                """;

        Map<String, Long> jobsBySource = new LinkedHashMap<>();
        long totalJobs = 0L;
        for (Map<String, Object> row : neo4jClient.query(bySourceCypher).bindAll(params).fetch().all()) {
            String src = String.valueOf(row.getOrDefault("source", "Unknown"));
            long cnt = ((Number) row.getOrDefault("cnt", 0L)).longValue();
            jobsBySource.put(src, cnt);
            totalJobs += cnt;
        }

        String countsCypher = (normSeniority == null && normSource == null && cutoffIso == null)
                ? """
                  OPTIONAL MATCH (s:Skill) WHERE coalesce(s.jobCount, 0) > 0
                  WITH count(DISTINCT s) AS totalSkills
                  OPTIONAL MATCH (c:Company)
                  RETURN totalSkills, count(DISTINCT c) AS totalCompanies
                  """
                : """
                  MATCH (j:Job)
                  WHERE ($seniority IS NULL OR j.seniority = $seniority)
                    AND ($source IS NULL OR toLower(j.source) = toLower($source))
                    AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                  OPTIONAL MATCH (j)-[:REQUIRES]->(s:Skill)
                  OPTIONAL MATCH (c:Company)-[:POSTED]->(j)
                  RETURN count(DISTINCT s) AS totalSkills, count(DISTINCT c) AS totalCompanies
                  """;

        long[] totals = neo4jClient.query(countsCypher)
                .bindAll(params)
                .fetchAs(long[].class)
                .mappedBy((ts, record) -> new long[]{
                        record.get("totalSkills").asLong(0L),
                        record.get("totalCompanies").asLong(0L)
                })
                .one()
                .orElse(new long[]{0L, 0L});

        return new GraphStatsView(totalJobs, totals[0], totals[1], jobsBySource);
    }

    /**
     * Returns skills ranked by job demand count, using fast pre-aggregated {@code s.jobCount}
     * when unfiltered or counting matching {@code :Job} nodes when any filter is active.
     */
    public List<SkillCountView> findTopSkills(
            String seniority,
            String source,
            Integer hoursOld,
            int limit,
            boolean includeEmpty
    ) {
        int safeLimit = clamp(limit, 1, 50_000);
        String normSeniority = normalizeSeniority(seniority);
        String normSource = normalizeOptional(source);
        String cutoffIso = computeCutoffIso(hoursOld);

        // fast path: read pre-aggregated jobCount directly when no job-level filters are active
        if (normSeniority == null && normSource == null && cutoffIso == null) {
            String cypher = """
                    MATCH (s:Skill)
                    WHERE $includeEmpty OR coalesce(s.jobCount, 0) > 0
                    RETURN s.id AS id, coalesce(s.jobCount, 0) AS jobCount
                    ORDER BY jobCount DESC, id ASC
                    LIMIT $limit
                    """;
            return List.copyOf(neo4jClient.query(cypher)
                    .bind(includeEmpty).to("includeEmpty")
                    .bind(safeLimit).to("limit")
                    .fetchAs(SkillCountView.class)
                    .mappedBy((ts, record) -> new SkillCountView(
                            record.get("id").asString(),
                            record.get("jobCount").asLong(0L)
                    ))
                    .all());
        }

        String cypher = includeEmpty
                ? """
                  MATCH (s:Skill)
                  OPTIONAL MATCH (j:Job)-[:REQUIRES]->(s)
                  WHERE ($seniority IS NULL OR j.seniority = $seniority)
                    AND ($source IS NULL OR toLower(j.source) = toLower($source))
                    AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                  RETURN s.id AS id, count(DISTINCT j) AS jobCount
                  ORDER BY jobCount DESC, id ASC
                  LIMIT $limit
                  """
                : """
                  MATCH (j:Job)-[:REQUIRES]->(s:Skill)
                  WHERE ($seniority IS NULL OR j.seniority = $seniority)
                    AND ($source IS NULL OR toLower(j.source) = toLower($source))
                    AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                  RETURN s.id AS id, count(DISTINCT j) AS jobCount
                  ORDER BY jobCount DESC, id ASC
                  LIMIT $limit
                  """;

        Map<String, Object> params = new HashMap<>();
        params.put("seniority", normSeniority);
        params.put("source", normSource);
        params.put("cutoff", cutoffIso);
        params.put("limit", safeLimit);

        return List.copyOf(neo4jClient.query(cypher)
                .bindAll(params)
                .fetchAs(SkillCountView.class)
                .mappedBy((ts, record) -> new SkillCountView(
                        record.get("id").asString(),
                        record.get("jobCount").asLong(0L)
                ))
                .all());
    }

    /**
     * Returns the strongest co-occurring skills for {@code skillId} (normalizing aliases first),
     * optionally scoped to the active seniority, source, and freshness filters.
     */
    public List<RelatedSkillView> findRelatedSkills(
            String skillId,
            String seniority,
            String source,
            Integer hoursOld,
            int limit
    ) {
        if (skillId == null || skillId.isBlank()) {
            return List.of();
        }
        int safeLimit = clamp(limit, 1, 100);
        String trimmed = skillId.trim().toLowerCase(Locale.ROOT);
        String normalizedId = skillCatalog != null ? skillCatalog.normalize(trimmed).orElse(trimmed) : trimmed;
        String normSeniority = normalizeSeniority(seniority);
        String normSource = normalizeOptional(source);
        String cutoffIso = computeCutoffIso(hoursOld);

        if (normSeniority == null && normSource == null && cutoffIso == null) {
            String cypher = """
                    MATCH (s1:Skill {id: $skillId})-[r:CO_OCCURS_WITH]-(s2:Skill)
                    RETURN s2.id AS id, coalesce(r.weight, 0) AS weight, coalesce(s2.jobCount, 0) AS jobCount
                    ORDER BY weight DESC, jobCount DESC
                    LIMIT $limit
                    """;

            return List.copyOf(neo4jClient.query(cypher)
                    .bind(normalizedId).to("skillId")
                    .bind(safeLimit).to("limit")
                    .fetchAs(RelatedSkillView.class)
                    .mappedBy((ts, record) -> new RelatedSkillView(
                            record.get("id").asString(),
                            record.get("weight").asLong(0L),
                            record.get("jobCount").asLong(0L)
                    ))
                    .all());
        }

        String cypher = """
                MATCH (s1:Skill {id: $skillId})<-[:REQUIRES]-(j:Job)-[:REQUIRES]->(s2:Skill)
                WHERE s2.id <> $skillId
                  AND ($seniority IS NULL OR j.seniority = $seniority)
                  AND ($source IS NULL OR toLower(j.source) = toLower($source))
                  AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                WITH s2, count(DISTINCT j) AS weight
                OPTIONAL MATCH (j2:Job)-[:REQUIRES]->(s2)
                WHERE ($seniority IS NULL OR j2.seniority = $seniority)
                  AND ($source IS NULL OR toLower(j2.source) = toLower($source))
                  AND ($cutoff IS NULL OR coalesce(j2.postedAt, j2.scrapedAt) >= datetime($cutoff))
                RETURN s2.id AS id, weight, count(DISTINCT j2) AS jobCount
                ORDER BY weight DESC, jobCount DESC
                LIMIT $limit
                """;

        Map<String, Object> params = new HashMap<>();
        params.put("skillId", normalizedId);
        params.put("seniority", normSeniority);
        params.put("source", normSource);
        params.put("cutoff", cutoffIso);
        params.put("limit", safeLimit);

        return List.copyOf(neo4jClient.query(cypher)
                .bindAll(params)
                .fetchAs(RelatedSkillView.class)
                .mappedBy((ts, record) -> new RelatedSkillView(
                        record.get("id").asString(),
                        record.get("weight").asLong(0L),
                        record.get("jobCount").asLong(0L)
                ))
                .all());
    }

    /**
     * Builds the {@code {nodes, edges}} co-occurrence graph payload for visualization and export.
     */
    public SkillGraphResponse getSkillGraph(
            int limit,
            long minWeight,
            String seniority,
            String source,
            Integer hoursOld,
            boolean includeEmpty
    ) {
        int safeLimit = clamp(limit, 1, 50_000);
        long safeMinWeight = Math.max(1L, minWeight);
        List<SkillCountView> nodes = findTopSkills(seniority, source, hoursOld, safeLimit, includeEmpty);
        if (nodes.isEmpty()) {
            return new SkillGraphResponse(List.of(), List.of());
        }

        List<String> skillIds = nodes.stream().map(SkillCountView::id).toList();
        String normSeniority = normalizeSeniority(seniority);
        String normSource = normalizeOptional(source);
        String cutoffIso = computeCutoffIso(hoursOld);

        Map<String, Object> params = new HashMap<>();
        params.put("skillIds", skillIds);
        params.put("minWeight", safeMinWeight);
        params.put("maxEdges", DEFAULT_MAX_EDGES);

        String cypher;
        if (normSeniority == null && normSource == null && cutoffIso == null) {
            cypher = """
                    MATCH (s1:Skill)-[r:CO_OCCURS_WITH]-(s2:Skill)
                    WHERE s1.id IN $skillIds
                      AND s2.id IN $skillIds
                      AND s1.id < s2.id
                      AND coalesce(r.weight, 0) >= $minWeight
                    RETURN s1.id AS source, s2.id AS target, coalesce(r.weight, 0) AS weight
                    ORDER BY weight DESC
                    LIMIT $maxEdges
                    """;
        } else {
            params.put("seniority", normSeniority);
            params.put("source", normSource);
            params.put("cutoff", cutoffIso);
            cypher = """
                    MATCH (s1:Skill)<-[:REQUIRES]-(j:Job)-[:REQUIRES]->(s2:Skill)
                    WHERE s1.id IN $skillIds
                      AND s2.id IN $skillIds
                      AND s1.id < s2.id
                      AND ($seniority IS NULL OR j.seniority = $seniority)
                      AND ($source IS NULL OR toLower(j.source) = toLower($source))
                      AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                    WITH s1.id AS source, s2.id AS target, count(DISTINCT j) AS weight
                    WHERE weight >= $minWeight
                    RETURN source, target, weight
                    ORDER BY weight DESC
                    LIMIT $maxEdges
                    """;
        }

        List<SkillGraphEdge> edges = List.copyOf(neo4jClient.query(cypher)
                .bindAll(params)
                .fetchAs(SkillGraphEdge.class)
                .mappedBy((ts, record) -> new SkillGraphEdge(
                        record.get("source").asString(),
                        record.get("target").asString(),
                        record.get("weight").asLong(0L)
                ))
                .all());

        return new SkillGraphResponse(nodes, edges);
    }

    /**
     * Queries job postings matching optional comma-separated skill filters (exact, canonical alias,
     * or substring), seniority, source, and freshness window, ordered newest-first.
     */
    public List<JobSummaryView> findJobs(String skillId, String seniority, String source, Integer hoursOld, int limit) {
        int safeLimit = clamp(limit, 1, 50_000);
        List<Map<String, String>> skillFilters = parseSkillFilters(skillId);
        String normSeniority = normalizeSeniority(seniority);
        String normSource = normalizeOptional(source);
        String cutoffIso = computeCutoffIso(hoursOld);

        String cypher = """
                MATCH (j:Job)
                WHERE ($seniority IS NULL OR j.seniority = $seniority)
                  AND ($source IS NULL OR toLower(j.source) = toLower($source))
                  AND (size($skillFilters) = 0 OR ALL(f IN $skillFilters WHERE EXISTS {
                      (j)-[:REQUIRES]->(req:Skill)
                      WHERE toLower(req.id) = f.canonical
                         OR toLower(req.id) CONTAINS f.query
                         OR replace(toLower(req.id), '_', ' ') CONTAINS f.spaced
                  }))
                  AND ($cutoff IS NULL OR coalesce(j.postedAt, j.scrapedAt) >= datetime($cutoff))
                OPTIONAL MATCH (c:Company)-[:POSTED]->(j)
                OPTIONAL MATCH (j)-[:REQUIRES]->(s:Skill)
                RETURN j.hashId AS hashId,
                       j.title AS title,
                       coalesce(c.name, '') AS company,
                       coalesce(j.location, '') AS location,
                       coalesce(j.seniority, 'UNKNOWN') AS seniority,
                       coalesce(j.source, '') AS source,
                       coalesce(j.url, '') AS url,
                       j.postedAt AS postedAt,
                       j.scrapedAt AS scrapedAt,
                       collect(DISTINCT s.id) AS skills
                ORDER BY coalesce(j.postedAt, j.scrapedAt) DESC
                LIMIT $limit
                """;

        Map<String, Object> params = new HashMap<>();
        params.put("skillFilters", skillFilters);
        params.put("seniority", normSeniority);
        params.put("source", normSource);
        params.put("cutoff", cutoffIso);
        params.put("limit", safeLimit);

        return List.copyOf(neo4jClient.query(cypher)
                .bindAll(params)
                .fetchAs(JobSummaryView.class)
                .mappedBy((ts, record) -> new JobSummaryView(
                        record.get("hashId").asString(""),
                        record.get("title").asString(""),
                        record.get("company").asString(""),
                        record.get("location").asString(""),
                        record.get("seniority").asString("UNKNOWN"),
                        record.get("source").asString(""),
                        record.get("url").asString(""),
                        extractInstant(record.get("postedAt")),
                        extractInstant(record.get("scrapedAt")),
                        record.get("skills").asList(Value::asString)
                ))
                .all());
    }

    private Instant extractInstant(Value value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return value.asZonedDateTime().toInstant();
        } catch (Exception ex) {
            try {
                return Instant.parse(value.asString());
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private List<Map<String, String>> parseSkillFilters(String rawSkills) {
        if (rawSkills == null || rawSkills.isBlank()) {
            return List.of();
        }
        List<Map<String, String>> filters = new ArrayList<>();
        for (String token : rawSkills.split(",")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (trimmed.isBlank()) {
                continue;
            }
            String spaced = trimmed.replace('_', ' ');
            String canonical = skillCatalog != null
                    ? skillCatalog.normalize(trimmed).orElse(trimmed)
                    : trimmed;
            filters.add(Map.of(
                    "query", trimmed,
                    "spaced", spaced,
                    "canonical", canonical
            ));
        }
        return filters;
    }

    private String computeCutoffIso(Integer hoursOld) {
        return (hoursOld != null && hoursOld > 0)
                ? Instant.now().minus(Duration.ofHours(hoursOld)).toString()
                : null;
    }

    private String normalizeSeniority(String seniority) {
        return (seniority == null || seniority.isBlank()) ? null : SeniorityLevel.parse(seniority).name();
    }

    private String normalizeOptional(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public record GraphStatsView(
            long totalJobs,
            long totalSkills,
            long totalCompanies,
            Map<String, Long> jobsBySource
    ) {}

    public record DeletedJobRef(String hashId, String externalId, String source, String url) {}

    public record SkillCountView(String id, long jobCount) {}

    public record RelatedSkillView(String id, long weight, long jobCount) {}

    public record SkillGraphEdge(String source, String target, long weight) {}

    public record SkillGraphResponse(List<SkillCountView> nodes, List<SkillGraphEdge> edges) {}

    public record JobSummaryView(
            String hashId,
            String title,
            String company,
            String location,
            String seniority,
            String source,
            String url,
            Instant postedAt,
            Instant scrapedAt,
            List<String> skills
    ) {}
}
