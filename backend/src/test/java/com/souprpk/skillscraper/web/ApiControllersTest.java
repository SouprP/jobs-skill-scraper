package com.souprpk.skillscraper.web;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.graph.SkillGraphStore.DeletedJobRef;
import com.souprpk.skillscraper.graph.SkillGraphStore.GraphStatsView;
import com.souprpk.skillscraper.graph.SkillGraphStore.RelatedSkillView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillCountView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphEdge;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphResponse;
import com.souprpk.skillscraper.pipeline.ExtractorMode;
import com.souprpk.skillscraper.pipeline.IngestionOrchestrator;
import com.souprpk.skillscraper.pipeline.JobDeduplicationService;
import com.souprpk.skillscraper.pipeline.JobExtractionQueueService;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ApiControllersTest {

    @Mock
    private IngestionOrchestrator orchestrator;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    @Mock
    private RedisProxyPoolService proxyPoolService;

    @Mock
    private SkillGraphStore graphStore;

    @Mock
    private JobDeduplicationService deduplicationService;

    @Mock
    private JobExtractionQueueService extractionQueue;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ApiController(orchestrator, runtimeConfigService, proxyPoolService, graphStore, deduplicationService, extractionQueue)
        ).build();
    }

    @Test
    void scraperRunReturnsAcceptedAndConflictWhenAlreadyRunning() throws Exception {
        when(orchestrator.triggerScrapeAsync(Set.of("linkedin", "justjoinit"))).thenReturn(true);
        mockMvc.perform(post("/api/scraper/run").param("sources", "linkedin,justjoinit"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.started").value(true));

        when(orchestrator.triggerScrapeAsync(Set.of())).thenReturn(false);
        mockMvc.perform(post("/api/scraper/run"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.started").value(false));

        when(orchestrator.stopCurrentScrape()).thenReturn(true);
        mockMvc.perform(post("/api/scraper/stop"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stopped").value(true));
    }

    @Test
    void configExtractorModeSwitchesBetweenRegexAndAi() throws Exception {
        RuntimeScraperConfig current = RuntimeScraperConfig.builder()
                .extractorMode(ExtractorMode.REGEX)
                .build();
        RuntimeScraperConfig updated = RuntimeScraperConfig.builder()
                .extractorMode(ExtractorMode.AI)
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(current);
        when(runtimeConfigService.updateConfig(any())).thenReturn(updated);

        mockMvc.perform(put("/api/config/extractor-mode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"AI\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extractorMode").value("AI"));
    }

    @Test
    void statusAndSkillGraphReturnExpectedPayloads() throws Exception {
        when(orchestrator.isRunning()).thenReturn(false);
        when(extractionQueue.isProcessing()).thenReturn(false);
        when(extractionQueue.getQueueSize()).thenReturn(5L);
        when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .autoScheduleEnabled(true)
                .proxyMode(ProxyMode.DIRECT)
                .extractorMode(ExtractorMode.REGEX)
                .sourceModes(Map.of(
                        "linkedin", ProxyMode.PROXIES,
                        "justjoinit", ProxyMode.DIRECT,
                        "nofluffjobs", ProxyMode.DISABLED
                ))
                .build());
        when(proxyPoolService.getAvailableProxyCount()).thenReturn(0L);

        mockMvc.perform(get("/api/scraper/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeProxyMode").value("DIRECT"))
                .andExpect(jsonPath("$.sourceModes.linkedin").value("PROXIES"))
                .andExpect(jsonPath("$.sourceModes.nofluffjobs").value("DISABLED"))
                .andExpect(jsonPath("$.extractorMode").value("REGEX"))
                .andExpect(jsonPath("$.extractionQueueSize").value(5));

        SkillGraphResponse graph = new SkillGraphResponse(
                List.of(new SkillCountView("java", 15), new SkillCountView("spring_boot", 12)),
                List.of(new SkillGraphEdge("java", "spring_boot", 10))
        );
        when(graphStore.getSkillGraph(50, 1L, "JUNIOR", null, 24, false)).thenReturn(graph);

        mockMvc.perform(get("/api/skills/graph").param("seniority", "JUNIOR").param("hoursOld", "24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[0].id").value("java"))
                .andExpect(jsonPath("$.edges[0].weight").value(10));

        when(graphStore.getGraphStats("JUNIOR", "JustJoinIT", 72)).thenReturn(
                new GraphStatsView(640L, 48L, 120L, Map.of("JustJoinIT", 640L))
        );
        mockMvc.perform(get("/api/stats")
                        .param("seniority", "JUNIOR")
                        .param("source", "JustJoinIT")
                        .param("hoursOld", "72"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalJobs").value(640))
                .andExpect(jsonPath("$.totalSkills").value(48))
                .andExpect(jsonPath("$.jobsBySource.JustJoinIT").value(640));

        when(graphStore.findRelatedSkills("java", "JUNIOR", "JustJoinIT", 72, 15))
                .thenReturn(List.of(new RelatedSkillView("spring_boot", 9L, 12L)));
        mockMvc.perform(get("/api/skills/java/related")
                        .param("seniority", "JUNIOR")
                        .param("source", "JustJoinIT")
                        .param("hoursOld", "72")
                        .param("limit", "15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("spring_boot"))
                .andExpect(jsonPath("$[0].weight").value(9));

        when(extractionQueue.clearQueue(true)).thenReturn(7L);
        mockMvc.perform(post("/api/scraper/queue/clear"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cleared").value(7));
    }

    @Test
    void deleteJobAndPurgeDatabasesClearNeo4jAndRedisAndRejectWhenRunning() throws Exception {
        when(orchestrator.isRunning()).thenReturn(false);
        when(extractionQueue.isProcessing()).thenReturn(false);
        List<DeletedJobRef> deleted = List.of(new DeletedJobRef("h1", "linkedin:101", "LinkedIn", "https://linkedin.com/jobs/view/101"));
        when(graphStore.deleteJobsByHashIds(List.of("h1"))).thenReturn(deleted);
        when(deduplicationService.removeJobs(deleted)).thenReturn(2L);

        mockMvc.perform(delete("/api/jobs/h1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedJobs").value(1))
                .andExpect(jsonPath("$.removedRedisKeys").value(2));

        when(graphStore.purgeAllGraphData()).thenReturn(42L);
        mockMvc.perform(post("/api/admin/purge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"includeConfig\":true,\"includeProxies\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedJobs").value(42))
                .andExpect(jsonPath("$.clearedDedup").value(true))
                .andExpect(jsonPath("$.clearedConfig").value(true));
        verify(deduplicationService).clearAllDedupKeys();
        verify(runtimeConfigService).resetToDefaults();
        verify(proxyPoolService, never()).clearPool();

        when(orchestrator.isRunning()).thenReturn(true);
        mockMvc.perform(post("/api/admin/purge"))
                .andExpect(status().isConflict());
    }
}
