package com.souprpk.skillscraper.web;

import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.graph.SkillGraphStore.JobSummaryView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillCountView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphEdge;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * REST endpoints exporting filtered Neo4j jobs, skills, co-occurrence edges, and combined snapshots
 * as downloadable RFC-4180 CSV or pretty-printed JSON attachments.
 */
@RestController
@RequestMapping("/api/export")
@RequiredArgsConstructor
public class ExportController {

    private static final int EXPORT_MAX_ROWS = 50_000;
    private static final DateTimeFormatter FILE_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final MediaType TEXT_CSV_UTF8 = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final SkillGraphStore graphStore;
    private final ObjectMapper objectMapper;

    @GetMapping("/jobs")
    public ResponseEntity<byte[]> exportJobs(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String skill,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        List<JobSummaryView> jobs = graphStore.findJobs(skill, seniority, source, hoursOld, EXPORT_MAX_ROWS);
        if (isJson(format)) {
            return buildAttachment(toPrettyJson(jobs), "jobs", "json", MediaType.APPLICATION_JSON);
        }
        return buildAttachment(formatJobsCsv(jobs), "jobs", "csv", TEXT_CSV_UTF8);
    }

    @GetMapping("/skills")
    public ResponseEntity<byte[]> exportSkills(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        List<SkillCountView> skills = graphStore.findTopSkills(seniority, source, hoursOld, EXPORT_MAX_ROWS, false);
        if (isJson(format)) {
            return buildAttachment(toPrettyJson(skills), "skills", "json", MediaType.APPLICATION_JSON);
        }
        return buildAttachment(formatSkillsCsv(skills), "skills", "csv", TEXT_CSV_UTF8);
    }

    @GetMapping("/cooccurrences")
    public ResponseEntity<byte[]> exportCoOccurrences(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(defaultValue = "1") long minWeight,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        SkillGraphResponse graph = graphStore.getSkillGraph(EXPORT_MAX_ROWS, minWeight, seniority, source, hoursOld, false);
        if (isJson(format)) {
            return buildAttachment(toPrettyJson(graph.edges()), "cooccurrences", "json", MediaType.APPLICATION_JSON);
        }
        return buildAttachment(formatCoOccurrencesCsv(graph.edges()), "cooccurrences", "csv", TEXT_CSV_UTF8);
    }

    /**
     * Exports a combined JSON snapshot of filtered jobs, skills, co-occurrence edges, and summary counts
     * from the same time window.
     */
    @GetMapping("/snapshot")
    public ResponseEntity<byte[]> exportSnapshot(
            @RequestParam(defaultValue = "1") long minWeight,
            @RequestParam(required = false) String seniority,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) Integer hoursOld
    ) {
        List<JobSummaryView> jobs = graphStore.findJobs(null, seniority, source, hoursOld, EXPORT_MAX_ROWS);
        SkillGraphResponse graph = graphStore.getSkillGraph(EXPORT_MAX_ROWS, minWeight, seniority, source, hoursOld, false);
        ExportSnapshot snapshot = new ExportSnapshot(
                Instant.now(),
                new SnapshotSummary(jobs.size(), graph.nodes().size(), graph.edges().size()),
                graph.nodes(),
                graph.edges(),
                jobs
        );
        return buildAttachment(toPrettyJson(snapshot), "snapshot", "json", MediaType.APPLICATION_JSON);
    }

    /**
     * Formats job summaries as RFC-4180 CSV with semicolon-delimited sorted skills.
     *
     * @param jobs job summaries to serialize
     * @return CSV text with header row
     */
    public static String formatJobsCsv(List<JobSummaryView> jobs) {
        StringBuilder sb = new StringBuilder();
        sb.append("hashId,title,company,location,seniority,source,url,postedAt,scrapedAt,skills\n");
        for (JobSummaryView job : jobs) {
            String skillsJoined = job.skills() == null ? "" : job.skills().stream()
                    .filter(s -> s != null && !s.isBlank())
                    .sorted()
                    .collect(Collectors.joining(";"));
            sb.append(csvCell(job.hashId())).append(',')
                    .append(csvCell(job.title())).append(',')
                    .append(csvCell(job.company())).append(',')
                    .append(csvCell(job.location())).append(',')
                    .append(csvCell(job.seniority())).append(',')
                    .append(csvCell(job.source())).append(',')
                    .append(csvCell(job.url())).append(',')
                    .append(csvCell(job.postedAt() != null ? job.postedAt().toString() : "")).append(',')
                    .append(csvCell(job.scrapedAt() != null ? job.scrapedAt().toString() : "")).append(',')
                    .append(csvCell(skillsJoined)).append('\n');
        }
        return sb.toString();
    }

    static String formatSkillsCsv(List<SkillCountView> skills) {
        StringBuilder sb = new StringBuilder();
        sb.append("id,jobCount\n");
        for (SkillCountView skill : skills) {
            sb.append(csvCell(skill.id())).append(',').append(skill.jobCount()).append('\n');
        }
        return sb.toString();
    }

    static String formatCoOccurrencesCsv(List<SkillGraphEdge> edges) {
        StringBuilder sb = new StringBuilder();
        sb.append("source,target,weight\n");
        for (SkillGraphEdge edge : edges) {
            sb.append(csvCell(edge.source())).append(',')
                    .append(csvCell(edge.target())).append(',')
                    .append(edge.weight()).append('\n');
        }
        return sb.toString();
    }

    static String csvCell(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        return needsQuotes ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
    }

    private boolean isJson(String format) {
        return format != null && format.trim().equalsIgnoreCase("json");
    }

    private String toPrettyJson(Object data) {
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(data);
    }

    private ResponseEntity<byte[]> buildAttachment(String content, String dataset, String ext, MediaType mediaType) {
        String filename = "skill-scraper-" + dataset + "-" + FILE_TS.format(Instant.now()) + "." + ext;
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mediaType);
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    public record SnapshotSummary(int totalJobs, int totalSkills, int totalEdges) {}

    public record ExportSnapshot(
            Instant exportedAt,
            SnapshotSummary summary,
            List<SkillCountView> skills,
            List<SkillGraphEdge> coOccurrences,
            List<JobSummaryView> jobs
    ) {}
}
