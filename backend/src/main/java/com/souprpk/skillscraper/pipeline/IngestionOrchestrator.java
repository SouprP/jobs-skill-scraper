package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.http.ScrapeBlockedException;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import com.souprpk.skillscraper.scrapers.JobScraperStrategy;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Stage 1 of the ingestion pipeline: runs each enabled job board on its own independent virtual
 * thread with independent lifecycle tracking, start/stop control, and live per-source summaries.
 * Unseen postings are pushed into the Redis-backed {@link JobExtractionQueueService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IngestionOrchestrator {

    private final JobDeduplicationService deduplicationService;
    private final JobExtractionQueueService extractionQueue;
    private final RuntimeConfigService runtimeConfigService;
    private final RedisProxyPoolService proxyPoolService;
    private final List<JobScraperStrategy> strategies;

    private final ExecutorService sourceExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<String, RunningSource> activeSources = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SourceRunStats> latestSourceStats = new ConcurrentHashMap<>();

    private final AtomicReference<Instant> lastRunStartedAt = new AtomicReference<>();
    private final AtomicReference<ScrapeRunSummary> lastRunSummary = new AtomicReference<>();
    private final AtomicReference<Instant> nextScheduledRunAt = new AtomicReference<>();

    @PreDestroy
    public void shutdown() {
        sourceExecutor.close();
    }

    /**
     * Polls every 5 seconds to trigger scheduled scrapes when {@code autoScheduleEnabled} is on.
     */
    @Scheduled(fixedDelay = 5000, initialDelayString = "${scraper.initial-delay-ms:15000}")
    public void scheduledJobScrape() {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        if (!config.isAutoScheduleEnabled()) {
            nextScheduledRunAt.set(null);
            return;
        }
        Instant now = Instant.now();
        Instant scheduled = nextScheduledRunAt.get();
        if (scheduled == null || !now.isBefore(scheduled)) {
            nextScheduledRunAt.set(now.plusMillis(config.getScheduleRateMs()));
            triggerScrapeAsync(Set.of());
        }
    }

    /**
     * Recalculates (or clears) the next scheduled scrape timestamp after runtime config changes.
     *
     * @param config newly saved runtime configuration
     */
    public void syncScheduleWithConfig(RuntimeScraperConfig config) {
        if (config == null || !config.isAutoScheduleEnabled()) {
            nextScheduledRunAt.set(null);
            return;
        }
        nextScheduledRunAt.set(Instant.now().plusMillis(config.getScheduleRateMs()));
    }

    /**
     * Returns the next scheduled scrape instant, or {@code null} when auto-scheduling is disabled.
     */
    public Instant getNextScheduledScrapeAt() {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        if (!config.isAutoScheduleEnabled()) {
            nextScheduledRunAt.set(null);
            return null;
        }
        Instant current = nextScheduledRunAt.get();
        if (current == null) {
            Instant next = Instant.now().plusMillis(config.getScheduleRateMs());
            nextScheduledRunAt.compareAndSet(null, next);
            return nextScheduledRunAt.get();
        }
        return current;
    }

    /**
     * Launches independent virtual-thread workers for the matching sources without blocking the caller.
     *
     * @param sourceFilter optional set of source keys to run; empty runs all non-disabled sources
     * @return {@code true} if at least one source worker was started
     */
    public boolean triggerScrapeAsync(Set<String> sourceFilter) {
        return !launchSources(normalizeFilter(sourceFilter)).isEmpty();
    }

    /**
     * Runs all enabled sources synchronously and waits until every launched source finishes.
     *
     * @return latest aggregated {@link ScrapeRunSummary}
     */
    public ScrapeRunSummary runJobScrape() {
        return runJobScrape(Set.of());
    }

    /**
     * Runs the filtered (or all enabled) sources in parallel and blocks until all launched workers complete.
     *
     * @param sourceFilter optional source keys; empty runs all enabled sources
     * @return latest aggregated {@link ScrapeRunSummary}
     */
    public ScrapeRunSummary runJobScrape(Set<String> sourceFilter) {
        List<Future<SourceRunStats>> launched = launchSources(normalizeFilter(sourceFilter));
        if (launched.isEmpty()) {
            log.info("All requested scrape sources are already running or disabled; skipping.");
            return lastRunSummary.get();
        }

        for (Future<SourceRunStats> future : launched) {
            try {
                future.get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // already handled and recorded inside the per-source worker
            }
        }
        return lastRunSummary.get();
    }

    public boolean isRunning() {
        return !activeSources.isEmpty();
    }

    public Set<String> getRunningSources() {
        return Set.copyOf(new TreeSet<>(activeSources.keySet()));
    }

    /**
     * Sends a cooperative stop + interrupt signal to every currently running source worker.
     *
     * @return {@code true} if at least one active worker was signalled
     */
    public boolean stopCurrentScrape() {
        return stopSources(Set.of());
    }

    /**
     * Sends a stop + interrupt signal to the matching active source workers (or all if {@code sourceFilter} is empty).
     *
     * @param sourceFilter optional set of source keys to stop
     * @return {@code true} if at least one running worker matched
     */
    public boolean stopSources(Set<String> sourceFilter) {
        Set<String> normalized = normalizeFilter(sourceFilter);
        List<String> targets = activeSources.keySet().stream()
                .filter(k -> normalized.isEmpty() || normalized.contains(k))
                .toList();
        if (targets.isEmpty()) {
            return false;
        }
        for (String key : targets) {
            RunningSource running = activeSources.get(key);
            if (running != null) {
                running.cancel();
            }
        }
        log.info("Stop signal sent to scrape source(s): {}", targets);
        return true;
    }

    public ScrapeRunSummary getLastRunSummary() {
        return lastRunSummary.get();
    }

    private List<Future<SourceRunStats>> launchSources(Set<String> sourceFilter) {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();

        List<JobScraperStrategy> candidates = strategies.stream()
                .filter(s -> {
                    String key = s.getSourceKey().toLowerCase(Locale.ROOT);
                    return sourceFilter.isEmpty() ? config.isSourceEnabled(key) : sourceFilter.contains(key);
                })
                .filter(s -> !activeSources.containsKey(s.getSourceKey().toLowerCase(Locale.ROOT)))
                .toList();

        if (candidates.isEmpty()) {
            return List.of();
        }

        Map<String, ProxyMode> launchedModes = new LinkedHashMap<>();
        for (JobScraperStrategy s : candidates) {
            launchedModes.put(s.getSourceKey(), config.getEffectiveTransportMode(s.getSourceKey()));
        }

        lastRunStartedAt.set(Instant.now());
        log.info("Launching independent scrape threads for {} source(s) {}: hoursOld={}, keywords={}, locations={}, seniorities={}",
                candidates.size(),
                launchedModes,
                config.getHoursOld(),
                config.getKeywords(), config.getLocations(), config.getSeniorityLevels());

        List<Future<SourceRunStats>> launched = new ArrayList<>();
        for (JobScraperStrategy strategy : candidates) {
            String sourceKey = strategy.getSourceKey().toLowerCase(Locale.ROOT);
            ProxyMode effectiveMode = config.getEffectiveTransportMode(sourceKey);
            RunningSource handle = new RunningSource();
            // register before submitting so a fast worker can never outrun map insertion
            if (activeSources.putIfAbsent(sourceKey, handle) != null) {
                continue;
            }

            Future<SourceRunStats> future = sourceExecutor.submit(() -> {
                long sourceStartMs = System.currentTimeMillis();
                SourceRunStats stats = null;
                try {
                    // await proxy refresh inside the proxy source's own thread so direct sources start immediately
                    if (effectiveMode.usesProxyPool()) {
                        log.info("[{}] Waiting for fresh proxy pool before starting scrape...", strategy.getSourceName());
                        if (!proxyPoolService.refreshBeforeScrape(Duration.ofSeconds(90))) {
                            log.warn("[{}] Proxy pool still empty after refresh; proceeding with automatic DIRECT fallback.",
                                    strategy.getSourceName());
                        }
                    }
                    if (handle.stopFlag.get() || Thread.currentThread().isInterrupted()) {
                        stats = new SourceRunStats(strategy.getSourceName(), 0, 0, 0, 0, 0, false, "Stopped by user");
                    } else {
                        stats = runStrategy(
                                strategy,
                                sourceKey,
                                config.getKeywords(),
                                config.getLocations(),
                                config.getSeniorityLevels(),
                                handle.stopFlag
                        );
                    }
                } catch (Exception ex) {
                    if (handle.stopFlag.get() || Thread.currentThread().isInterrupted()) {
                        stats = new SourceRunStats(strategy.getSourceName(), 0, 0, 0, 0, 0, false, "Stopped by user");
                    } else {
                        log.error("[{}] Unhandled worker failure: {}", strategy.getSourceName(), ex.getMessage(), ex);
                        stats = new SourceRunStats(strategy.getSourceName(), 0, 0, 0, 0, 1, false, ex.getMessage());
                    }
                } finally {
                    activeSources.remove(sourceKey, handle);
                    if (stats != null) {
                        latestSourceStats.put(sourceKey, stats);
                        publishSummarySnapshot(config);
                        if (stats.queued() > 0 || extractionQueue.getQueueSize() > 0) {
                            extractionQueue.triggerDrainAsync();
                        }
                        log.info("[{}] Finished independent scrape in {} ms: {}",
                                strategy.getSourceName(), System.currentTimeMillis() - sourceStartMs, stats);
                    }
                }
                return stats;
            });

            handle.attach(future);
            launched.add(future);
        }

        return launched;
    }

    // synchronized so two finishing source threads can never overwrite a newer summary with a stale snapshot
    private synchronized void publishSummarySnapshot(RuntimeScraperConfig config) {
        Instant started = lastRunStartedAt.get();
        Instant now = Instant.now();
        Map<String, SourceRunStats> ordered = new LinkedHashMap<>();
        new TreeSet<>(latestSourceStats.keySet()).forEach(k -> ordered.put(k, latestSourceStats.get(k)));
        lastRunSummary.set(new ScrapeRunSummary(started != null ? started : now, now, ordered));
        if (activeSources.isEmpty() && config.isAutoScheduleEnabled()) {
            nextScheduledRunAt.set(now.plusMillis(config.getScheduleRateMs()));
        }
    }

    private SourceRunStats runStrategy(
            JobScraperStrategy strategy,
            String sourceKey,
            List<String> keywords,
            List<String> locations,
            Set<SeniorityLevel> seniorities,
            AtomicBoolean stopFlag
    ) {
        MutableSourceStats stats = new MutableSourceStats();
        Predicate<String> alreadySeenExternalId = jobId -> {
            boolean seen = deduplicationService.isExternalIdSeen(sourceKey, jobId);
            if (seen) {
                stats.skippedDuplicates++;
            }
            return seen;
        };
        BiPredicate<String, String> alreadySeenCompanyTitle = (company, title) -> {
            String hash = deduplicationService.computeJobHash(company, title, strategy.getSourceName());
            boolean seen = deduplicationService.isJobSeen(hash) || extractionQueue.isQueued(hash);
            if (seen) {
                stats.skippedDuplicates++;
            }
            return seen;
        };

        // stream each scraped job straight into redis and kick the extraction worker right away
        Consumer<JobPosting> onJobScraped = job -> {
            stats.scraped++;
            if (enqueueUnseenJob(sourceKey, job, seniorities, stats)) {
                extractionQueue.triggerDrainAsync();
            }
        };

        for (String location : locations) {
            for (String keyword : keywords) {
                if (stopFlag.get() || Thread.currentThread().isInterrupted()) {
                    stats.lastError = "Stopped by user";
                    log.info("[{}] Scrape stopped by user.", strategy.getSourceName());
                    break;
                }
                try {
                    strategy.scrapeJobs(
                            keyword, location, seniorities, alreadySeenExternalId, alreadySeenCompanyTitle, onJobScraped);
                } catch (ScrapeBlockedException ex) {
                    stats.blocked = true;
                    stats.errors++;
                    stats.lastError = ex.getMessage();
                    log.warn("[{}] Source blocked (HTTP {}): {}. Skipping remaining keywords.",
                            strategy.getSourceName(), ex.getStatusCode(), ex.getMessage());
                    break;
                } catch (Exception ex) {
                    if (stopFlag.get() || Thread.currentThread().isInterrupted()) {
                        stats.lastError = "Stopped by user";
                        log.info("[{}] Scrape stopped by user.", strategy.getSourceName());
                        break;
                    }
                    stats.errors++;
                    stats.lastError = ex.getMessage();
                    log.error("[{}] Error scraping keyword='{}', location='{}': {}",
                            strategy.getSourceName(), keyword, location, ex.getMessage(), ex);
                }
            }
            if (stats.blocked || stopFlag.get() || Thread.currentThread().isInterrupted()) {
                break;
            }
        }

        return stats.toImmutable(strategy.getSourceName());
    }

    private boolean enqueueUnseenJob(
            String sourceKey,
            JobPosting job,
            Set<SeniorityLevel> allowedSeniorities,
            MutableSourceStats stats
    ) {
        SeniorityLevel seniority = job.seniority() != null ? job.seniority() : SeniorityLevel.UNKNOWN;
        if (!seniority.matchesFilter(allowedSeniorities)) {
            stats.skippedSeniority++;
            return false;
        }

        String jobHash = deduplicationService.computeJobHash(job);
        if (deduplicationService.isJobSeen(jobHash)) {
            stats.skippedDuplicates++;
            return false;
        }

        if (extractionQueue.enqueue(jobHash, sourceKey, job)) {
            stats.queued++;
            return true;
        }
        stats.skippedDuplicates++;
        return false;
    }

    private Set<String> normalizeFilter(Set<String> sourceFilter) {
        Set<String> result = new LinkedHashSet<>();
        if (sourceFilter != null) {
            for (String s : sourceFilter) {
                if (s != null && !s.isBlank()) {
                    result.add(s.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return result;
    }

    private static final class RunningSource {
        final AtomicBoolean stopFlag = new AtomicBoolean(false);
        volatile Future<SourceRunStats> future;

        void attach(Future<SourceRunStats> submitted) {
            this.future = submitted;
            if (stopFlag.get()) {
                submitted.cancel(true);
            }
        }

        void cancel() {
            stopFlag.set(true);
            Future<SourceRunStats> current = future;
            if (current != null) {
                current.cancel(true);
            }
        }
    }

    private static final class MutableSourceStats {
        int scraped;
        int queued;
        int skippedDuplicates;
        int skippedSeniority;
        int errors;
        boolean blocked;
        String lastError;

        SourceRunStats toImmutable(String sourceName) {
            return new SourceRunStats(
                    sourceName, scraped, queued, skippedDuplicates, skippedSeniority, errors, blocked, lastError);
        }
    }

    public record SourceRunStats(
            String sourceName,
            int scraped,
            int queued,
            int skippedDuplicates,
            int skippedSeniority,
            int errors,
            boolean blocked,
            String lastError
    ) {}

    public record ScrapeRunSummary(
            Instant startedAt,
            Instant finishedAt,
            Map<String, SourceRunStats> sources
    ) {}
}
