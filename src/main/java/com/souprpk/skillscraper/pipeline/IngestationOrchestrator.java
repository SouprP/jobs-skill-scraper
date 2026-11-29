package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.pipeline.extractors.DynamicSkillExtractorService;
import com.souprpk.skillscraper.pipeline.extractors.RegexSkillExtractor;
import com.souprpk.skillscraper.repositories.JobRepository;
import com.souprpk.skillscraper.scrapers.JobScraperStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IngestationOrchestrator {
    private final StringRedisTemplate redisTemplate;
    private final String JOBS_HASH_REDIS_KEY = "jobs:dedup:seen";

    private final JobRepository jobRepository;

    private final DynamicSkillExtractorService skillExtractor;
    private final List<JobScraperStrategy> strategies;
    // private Kafka

    private final List<String> keywordMatrix = List.of("Java", "Spring Boot", "Software Engineer", "Backend Engineer", "Java Microservices");
    private final String positions = "(intern OR junior OR graduate OR stażysta)";
    private final String locations = "Poland";

    @Scheduled(fixedRate = 72000000)
    public void runJobScrape(){
        for(String keyword : keywordMatrix)
            for(JobScraperStrategy strategy : strategies){
                // String fullQuery = "( " + keyword + " ) AND " + positions;
                String fullQuery = keyword;

                List<JobPosting> jobs = strategy.scrapeJobs(fullQuery, locations);
                processAndDeduplicate(jobs);
            }
    }

    private void processAndDeduplicate(List<JobPosting> jobs){
        for(JobPosting job : jobs){
            String rawKey = (job.company().trim() + ":" + job.title().trim() + ":" + job.source()).toLowerCase();
            String jobHash = DigestUtils.md5DigestAsHex(rawKey.getBytes(StandardCharsets.UTF_8));

            Long isNew = redisTemplate.opsForSet().add(JOBS_HASH_REDIS_KEY, jobHash);

            // already processed the job in another run, skip it
            if(isNew == null || isNew == 0L)
                continue;

            Set<String> skills = skillExtractor.extractSkills(job.title(), job.descHtml());


            skills = skills.stream()
                    .map(String::trim)
                    .map(String::toLowerCase)
                    .map(s -> s.replace(" ", "_"))
                    .collect(Collectors.toSet());

            if(skills.isEmpty())
                continue;

            jobRepository.upsertJobWithSkills(
                    jobHash,
                    job.company().trim(),
                    job.title().trim(),
                    job.location().trim(),
                    job.url(),
                    job.source(),
                    skills
            );
        }
    }

}
