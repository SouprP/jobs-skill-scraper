package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Redis-backed persistent FIFO extraction queue ({@code jobs:extract:queue}).
 * <p>
 * Scrapers enqueue unseen {@link JobPosting} payloads quickly, while a single sequential
 * background worker drains them one at a time through {@link SkillExtractorService} (avoiding
 * concurrent GPU/RAM contention on local LLMs) and persists extracted skills into Neo4j.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobExtractionQueueService {

    public static final String QUEUE_REDIS_KEY = "jobs:extract:queue";
    public static final String QUEUED_HASHES_REDIS_KEY = "jobs:extract:queued";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final SkillExtractorService skillExtractor;
    private final SkillGraphStore graphStore;
    private final JobDeduplicationService deduplicationService;

    private final AtomicBoolean processing = new AtomicBoolean(false);
    private final AtomicBoolean abortRequested = new AtomicBoolean(false);
    private final AtomicLong processedCount = new AtomicLong(0);
    private final AtomicLong failedCount = new AtomicLong(0);
    private final AtomicReference<String> currentJobTitle = new AtomicReference<>(null);
    private final AtomicReference<Thread> activeWorker = new AtomicReference<>(null);

    public boolean isQueued(String jobHash) {
        if (jobHash == null || jobHash.isBlank()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(QUEUED_HASHES_REDIS_KEY, jobHash));
        } catch (Exception ex) {
            log.warn("Redis queue membership check failed for {}: {}", jobHash, ex.getMessage());
            return false;
        }
    }

    /**
     * Pushes an unseen posting onto the tail of the Redis extraction queue, ignoring hashes already queued.
     *
     * @param jobHash   MD5 content hash
     * @param sourceKey lowercase source key
     * @param job       scraped job posting payload
     * @return {@code true} if newly enqueued, {@code false} if already queued or failed
     */
    public boolean enqueue(String jobHash, String sourceKey, JobPosting job) {
        if (jobHash == null || jobHash.isBlank() || job == null) {
            return false;
        }
        try {
            // guard with a redis set so parallel keyword scrapes never enqueue the same job twice
            Long added = redisTemplate.opsForSet().add(QUEUED_HASHES_REDIS_KEY, jobHash);
            if (added == null || added == 0L) {
                return false;
            }
            String payload = objectMapper.writeValueAsString(new QueuedJob(jobHash, sourceKey, job));
            redisTemplate.opsForList().rightPush(QUEUE_REDIS_KEY, payload);
            return true;
        } catch (Exception ex) {
            try {
                redisTemplate.opsForSet().remove(QUEUED_HASHES_REDIS_KEY, jobHash);
            } catch (Exception ignored) {
            }
            log.error("Failed to enqueue job [{}] into Redis queue: {}", job.title(), ex.getMessage());
            return false;
        }
    }

    public long getQueueSize() {
        try {
            Long size = redisTemplate.opsForList().size(QUEUE_REDIS_KEY);
            return size != null ? size : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    public boolean isProcessing() {
        return processing.get();
    }

    public long getProcessedCount() {
        return processedCount.get();
    }

    public long getFailedCount() {
        return failedCount.get();
    }

    public String getCurrentJobTitle() {
        return currentJobTitle.get();
    }

    /**
     * Clears pending items from the Redis extraction queue without interrupting an active worker.
     *
     * @return number of pending items removed
     */
    public long clearQueue() {
        return clearQueue(false);
    }

    /**
     * Clears pending items from the Redis extraction queue and optionally interrupts an in-flight
     * extraction (such as a slow local LLM HTTP call).
     *
     * @param interruptActive {@code true} to interrupt the active drain thread immediately
     * @return number of pending items that were in the queue
     */
    public long clearQueue(boolean interruptActive) {
        long previous = getQueueSize();
        if (interruptActive && processing.get()) {
            abortRequested.set(true);
        }
        try {
            redisTemplate.delete(List.of(QUEUE_REDIS_KEY, QUEUED_HASHES_REDIS_KEY));
        } catch (Exception ex) {
            log.warn("Failed to clear Redis extraction queue: {}", ex.getMessage());
        }
        if (interruptActive) {
            // interrupt any slow in-flight llm request so the user doesn't wait 45s for timeout
            Thread worker = activeWorker.get();
            if (worker != null) {
                worker.interrupt();
            }
        }
        return previous;
    }

    /**
     * Starts an asynchronous virtual-thread drain if no worker is already running.
     */
    public void triggerDrainAsync() {
        if (processing.get()) {
            return;
        }
        Thread.ofVirtual().name("extraction-queue-worker").start(this::drainQueue);
    }

    @Scheduled(fixedDelay = 1500)
    public void scheduledDrain() {
        if (getQueueSize() > 0) {
            drainQueue();
        }
    }

    /**
     * Drains all currently queued jobs sequentially (concurrency = 1).
     *
     * @return number of jobs newly persisted to Neo4j during this drain cycle.
     */
    public int drainQueue() {
        if (!processing.compareAndSet(false, true)) {
            return 0;
        }
        abortRequested.set(false);
        activeWorker.set(Thread.currentThread());
        int persisted = 0;
        try {
            while (!abortRequested.get() && !Thread.currentThread().isInterrupted()) {
                String raw = popNext();
                if (raw == null || raw.isBlank()) {
                    break;
                }
                if (processSingleRawItem(raw)) {
                    persisted++;
                }
            }
        } finally {
            activeWorker.set(null);
            abortRequested.set(false);
            currentJobTitle.set(null);
            processing.set(false);
        }
        return persisted;
    }

    private String popNext() {
        try {
            return redisTemplate.opsForList().leftPop(QUEUE_REDIS_KEY);
        } catch (Exception ex) {
            log.warn("Failed popping from Redis extraction queue: {}", ex.getMessage());
            return null;
        }
    }

    private boolean processSingleRawItem(String raw) {
        QueuedJob item;
        try {
            item = objectMapper.readValue(raw, QueuedJob.class);
        } catch (Exception ex) {
            failedCount.incrementAndGet();
            log.warn("Skipping malformed queued job payload: {}", ex.getMessage());
            return false;
        }

        JobPosting job = item.job();
        String jobHash = item.jobHash();
        String sourceKey = item.sourceKey();
        currentJobTitle.set(job.title() + " (" + job.source() + ")");

        try {
            if (deduplicationService.isJobSeen(jobHash)) {
                return false;
            }

            Set<String> normalizedSkills = skillExtractor.extractAndNormalize(
                    job.title(), job.descHtml(), job.structuredSkills());
            if (normalizedSkills.isEmpty()) {
                log.debug("[Queue] No recognized skills for [{}] at [{}], skipping Neo4j persist.",
                        job.title(), job.company());
                return false;
            }

            SeniorityLevel seniority = job.seniority() != null ? job.seniority() : SeniorityLevel.UNKNOWN;
            String postedAtIso = job.postedAt() != null ? job.postedAt().toString() : null;
            String externalId = (job.jobId() != null && !job.jobId().isBlank())
                    ? sourceKey + ":" + job.jobId()
                    : null;

            // persist to neo4j before marking seen in redis so a db failure never hides the job permanently
            boolean created = graphStore.upsertJobWithSkills(
                    jobHash,
                    job.company().trim(),
                    job.title().trim(),
                    job.location().trim(),
                    job.url(),
                    job.source(),
                    seniority.name(),
                    postedAtIso,
                    normalizedSkills,
                    externalId
            );
            deduplicationService.markSeen(jobHash, sourceKey, job.jobId());
            processedCount.incrementAndGet();
            if (created) {
                log.info("[Queue] Persisted [{}] at [{}] ({}, {} skills)",
                        job.title(), job.company(), job.source(), normalizedSkills.size());
            }
            return created;
        } catch (Exception ex) {
            // don't count an intentional stop/clear as an extraction failure
            if (abortRequested.get() || Thread.currentThread().isInterrupted()) {
                log.info("[Queue] Aborted in-flight extraction for [{}] by user request.", job.title());
                return false;
            }
            failedCount.incrementAndGet();
            log.error("[Queue] Failed extracting/persisting [{}] at [{}]: {}",
                    job.title(), job.company(), ex.getMessage(), ex);
            return false;
        } finally {
            try {
                redisTemplate.opsForSet().remove(QUEUED_HASHES_REDIS_KEY, jobHash);
            } catch (Exception ignored) {
            }
        }
    }

    public record QueuedJob(String jobHash, String sourceKey, JobPosting job) {}
}
