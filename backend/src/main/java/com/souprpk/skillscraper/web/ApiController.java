package com.souprpk.skillscraper.web;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.graph.SkillGraphStore.DeletedJobRef;
import com.souprpk.skillscraper.graph.SkillGraphStore.GraphStatsView;
import com.souprpk.skillscraper.graph.SkillGraphStore.JobSummaryView;
import com.souprpk.skillscraper.graph.SkillGraphStore.RelatedSkillView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillCountView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphResponse;
import com.souprpk.skillscraper.pipeline.ExtractorMode;
import com.souprpk.skillscraper.pipeline.IngestionOrchestrator;
import com.souprpk.skillscraper.pipeline.IngestionOrchestrator.ScrapeRunSummary;
import com.souprpk.skillscraper.pipeline.JobDeduplicationService;
import com.souprpk.skillscraper.pipeline.JobExtractionQueueService;
import com.souprpk.skillscraper.pipeline.SkillCatalog;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Main local REST API for controlling scrapes, editing runtime config, querying Neo4j analytics,
 * and managing job deletions / database purges.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ApiController {

    private final IngestionOrchestrator orchestrator;
    private final RuntimeConfigService runtimeConfigService;
    private final RedisProxyPoolService proxyPoolService;
    private final SkillGraphStore graphStore;
    private final JobDeduplicationService deduplicationService;
    private final JobExtractionQueueService extractionQueue;

    // scraper control & status

    /**
     * Triggers an asynchronous scrape for the comma-separated {@code sources} or all enabled sources.
     */
    @PostMapping("/scraper/run")
    public ResponseEntity<TriggerResponse> triggerScrape(
            @RequestParam(name = "sources", required = false) String sourcesParam
    ) {
        Set<String> sourceFilter = parseSources(sourcesParam);
        if (!orchestrator.triggerScrapeAsync(sourceFilter)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new TriggerResponse(false, "A scrape run is already in progress.", sourceFilter));
        }
        return ResponseEntity.accepted()
                .body(new TriggerResponse(true, "Scrape run started.", sourceFilter));
    }

    @PostMapping("/scraper/stop")
    public ResponseEntity<Map<String, Object>> stopScrape(
            @RequestParam(name = "sources", required = false) String sourcesParam
    ) {
        Set<String> sourceFilter = parseSources(sourcesParam);
        boolean stopped = sourceFilter.isEmpty()
                ? orchestrator.stopCurrentScrape()
                : orchestrator.stopSources(sourceFilter);
        return ResponseEntity.ok(Map.of(
                "stopped", stopped,
                "sources", sourceFilter,
                "message", stopped
                        ? (sourceFilter.isEmpty()
                            ? "Stop signal sent to all active scrape sources."
                            : "Stop signal sent to: " + String.join(", ", sourceFilter))
                        : "No matching scrape source is currently running."
        ));
    }

    /**
     * Returns live scraping, queue extraction, proxy pool, and schedule status for the UI and MCP clients.
     */
    @GetMapping("/scraper/status")
    public ScraperStatusResponse getStatus() {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        return new ScraperStatusResponse(
                orchestrator.isRunning(),
                orchestrator.getRunningSources(),
                extractionQueue.isProcessing(),
                extractionQueue.getQueueSize(),
                extractionQueue.getCurrentJobTitle(),
                extractionQueue.getProcessedCount(),
                extractionQueue.getFailedCount(),
                config.isAutoScheduleEnabled(),
                orchestrator.getNextScheduledScrapeAt(),
                config.getProxyMode(),
                proxyPoolService.getAvailableProxyCount(),
                proxyPoolService.getLastRefreshedAt(),
                config.getExtractorMode() != null ? config.getExtractorMode() : ExtractorMode.REGEX,
                config.getSourceModes(),
                orchestrator.getLastRunSummary()
        );
    }

    @PostMapping("/scraper/queue/clear")
    public ResponseEntity<Map<String, Object>> clearExtractionQueue() {
        long cleared = extractionQueue.clearQueue(true);
        return ResponseEntity.ok(Map.of(
                "cleared", cleared,
                "message", "Stopped active extraction and cleared " + cleared + " pending job(s) from the Redis queue."
        ));
    }

    @PostMapping("/scraper/proxies/refresh")
    public ResponseEntity<Map<String, Object>> refreshProxyPool() {
        return ResponseEntity.ok(Map.of(
                "refreshed", true,
                "aliveProxies", proxyPoolService.refreshProxyPool()
        ));
    }

    // runtime config

    @GetMapping("/config")
    public RuntimeScraperConfig getConfig() {
        return runtimeConfigService.getConfig();
    }

    /**
     * Saves updated runtime config to Redis and immediately resyncs the auto-scrape schedule.
     */
    @PutMapping("/config")
    public RuntimeScraperConfig updateConfig(@RequestBody RuntimeScraperConfig config) {
        RuntimeScraperConfig updated = runtimeConfigService.updateConfig(config);
        orchestrator.syncScheduleWithConfig(updated);
        return updated;
    }

    @PutMapping("/config/extractor-mode")
    public RuntimeScraperConfig updateExtractorMode(@RequestBody ExtractorModeRequest request) {
        // clone via toBuilder so we never mutate the shared cached config instance in place
        RuntimeScraperConfig updated = runtimeConfigService.getConfig().toBuilder()
                .extractorMode(request != null && request.mode() != null ? request.mode() : ExtractorMode.REGEX)
                .build();
        return runtimeConfigService.updateConfig(updated);
    }

    @GetMapping("/config/default-regex-skills")
    public Map<String, List<String>> getDefaultRegexSkills() {
        return SkillCatalog.defaultRegexSkills();
    }

    // skill graph & jobs

    /**
     * Returns exact Neo4j aggregate counts (jobs, skills, companies, and per-source breakdown).
     */
    @GetMapping("/stats")
    public GraphStatsView getStats(
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        return graphStore.getGraphStats(seniority, source, hoursOld);
    }

    @GetMapping("/skills/top")
    public List<SkillCountView> getTopSkills(
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        return graphStore.findTopSkills(seniority, source, hoursOld, limit, false);
    }

    @GetMapping("/skills/{skillId}/related")
    public List<RelatedSkillView> getRelatedSkills(
            @PathVariable String skillId,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld,
            @RequestParam(defaultValue = "10") int limit
    ) {
        return graphStore.findRelatedSkills(skillId, seniority, source, hoursOld, limit);
    }

    @GetMapping("/skills/graph")
    public SkillGraphResponse getSkillGraph(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "1") long minWeight,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld,
            @RequestParam(defaultValue = "false") boolean includeEmpty
    ) {
        return graphStore.getSkillGraph(limit, minWeight, seniority, source, hoursOld, includeEmpty);
    }

    @GetMapping("/jobs")
    public List<JobSummaryView> getJobs(
            @RequestParam(required = false) String skill,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld,
            @RequestParam(defaultValue = "50") int limit
    ) {
        return graphStore.findJobs(skill, seniority, source, hoursOld, limit);
    }

    // delete specific jobs & database purge

    @DeleteMapping("/jobs/{hashId}")
    public ResponseEntity<DeleteJobsResponse> deleteJob(@PathVariable String hashId) {
        return deleteJobs(new DeleteJobsRequest(List.of(hashId)));
    }

    /**
     * Deletes specific jobs from Neo4j and removes their matching dedup keys from Redis.
     */
    @PostMapping("/jobs/delete")
    public ResponseEntity<DeleteJobsResponse> deleteJobs(@RequestBody DeleteJobsRequest request) {
        // block mutations while workers are writing so neo4j counts and redis dedup keys stay consistent
        if (orchestrator.isRunning() || extractionQueue.isProcessing()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new DeleteJobsResponse(0, 0, "Cannot delete jobs while scraping or extraction is in progress."));
        }
        List<String> hashIds = request != null && request.hashIds() != null ? request.hashIds() : List.of();
        List<DeletedJobRef> deleted = graphStore.deleteJobsByHashIds(hashIds);
        long removedRedis = deduplicationService.removeJobs(deleted);
        String msg = deleted.isEmpty()
                ? "No matching jobs found to delete."
                : "Deleted " + deleted.size() + " job(s) from Neo4j and cleared " + removedRedis + " Redis dedup key(s).";
        return ResponseEntity.ok(new DeleteJobsResponse(deleted.size(), removedRedis, msg));
    }

    /**
     * Purges either a single job board or all Neo4j graph data, Redis dedup caches, extraction queue,
     * and optionally saved runtime config or the validated proxy pool.
     */
    @PostMapping("/admin/purge")
    public ResponseEntity<PurgeResponse> purgeDatabases(@RequestBody(required = false) PurgeRequest request) {
        if (orchestrator.isRunning() || extractionQueue.isProcessing()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new PurgeResponse(0, false, false, false, null,
                            "Cannot purge databases while scraping or extraction is in progress."));
        }

        String source = request != null && request.source() != null && !request.source().isBlank()
                ? request.source().trim()
                : null;
        boolean includeConfig = request != null && request.includeConfig();
        boolean includeProxies = request != null && request.includeProxies();

        if (source != null) {
            List<DeletedJobRef> deleted = graphStore.deleteJobsBySource(source);
            deduplicationService.removeJobs(deleted);
            deduplicationService.removeSourceExternalIds(source);
            return ResponseEntity.ok(new PurgeResponse(
                    deleted.size(),
                    true,
                    false,
                    false,
                    source,
                    "Purged " + deleted.size() + " job(s) for source '" + source + "' from Neo4j and Redis."
            ));
        }

        long deletedJobs = graphStore.purgeAllGraphData();
        deduplicationService.clearAllDedupKeys();
        extractionQueue.clearQueue();
        if (includeConfig) {
            runtimeConfigService.resetToDefaults();
            orchestrator.syncScheduleWithConfig(runtimeConfigService.getConfig());
        }
        if (includeProxies) {
            proxyPoolService.clearPool();
        }
        return ResponseEntity.ok(new PurgeResponse(
                deletedJobs,
                true,
                includeConfig,
                includeProxies,
                null,
                "Purged all Neo4j graph data (" + deletedJobs + " jobs), Redis extraction queue, and dedup caches"
                        + (includeConfig ? " + runtime config" : "")
                        + (includeProxies ? " + proxy pool" : "")
                        + "."
        ));
    }

    private Set<String> parseSources(String sourcesParam) {
        Set<String> result = new LinkedHashSet<>();
        if (sourcesParam == null || sourcesParam.isBlank()) {
            return result;
        }
        Arrays.stream(sourcesParam.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(String::toLowerCase)
                .forEach(result::add);
        return result;
    }

    public record TriggerResponse(boolean started, String message, Set<String> sources) {}

    public record ExtractorModeRequest(ExtractorMode mode) {}

    public record DeleteJobsRequest(List<String> hashIds) {}

    public record DeleteJobsResponse(int deletedJobs, long removedRedisKeys, String message) {}

    public record PurgeRequest(String source, boolean includeConfig, boolean includeProxies) {}

    public record PurgeResponse(
            long deletedJobs,
            boolean clearedDedup,
            boolean clearedConfig,
            boolean clearedProxies,
            String source,
            String message
    ) {}

    public record ScraperStatusResponse(
            boolean running,
            Set<String> runningSources,
            boolean extracting,
            long extractionQueueSize,
            String currentExtractingJob,
            long extractedInSession,
            long extractionFailuresInSession,
            boolean autoScheduleEnabled,
            Instant nextScheduledScrapeAt,
            ProxyMode activeProxyMode,
            long availableProxies,
            Instant lastProxyRefreshAt,
            ExtractorMode extractorMode,
            Map<String, ProxyMode> sourceModes,
            ScrapeRunSummary lastRunSummary
    ) {}
}
