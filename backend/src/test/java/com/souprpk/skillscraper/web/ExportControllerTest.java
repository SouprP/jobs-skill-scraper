package com.souprpk.skillscraper.web;

import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.graph.SkillGraphStore.JobSummaryView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillCountView;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphEdge;
import com.souprpk.skillscraper.graph.SkillGraphStore.SkillGraphResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ExportControllerTest {

    @Mock
    private SkillGraphStore graphStore;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ExportController(graphStore, JsonMapper.builder().build())
        ).build();
    }

    @Test
    void formatJobsCsvEscapesQuotesCommasAndSortsSkills() {
        JobSummaryView job = new JobSummaryView(
                "hash-123",
                "Junior \"Java\", Backend Engineer",
                "Acme, Sp. z o.o.",
                "Warsaw",
                "JUNIOR",
                "JustJoinIT",
                "https://justjoin.it/job-offer/123",
                Instant.parse("2026-12-24T09:00:00Z"),
                Instant.parse("2026-12-24T10:00:00Z"),
                List.of("spring_boot", "java", "docker")
        );

        String csv = ExportController.formatJobsCsv(List.of(job));

        assertThat(csv).startsWith("hashId,title,company,location,seniority,source,url,postedAt,scrapedAt,skills\n");
        assertThat(csv).contains("\"Junior \"\"Java\"\", Backend Engineer\",\"Acme, Sp. z o.o.\"");
        assertThat(csv).contains("docker;java;spring_boot");
    }

    @Test
    void exportEndpointsReturnCsvAttachmentsAndSnapshotJson() throws Exception {
        when(graphStore.findTopSkills(isNull(), isNull(), eq(72), anyInt(), eq(false)))
                .thenReturn(List.of(new SkillCountView("java", 12), new SkillCountView("docker", 8)));

        mockMvc.perform(get("/api/export/skills").param("format", "csv").param("hoursOld", "72"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(content().string("id,jobCount\njava,12\ndocker,8\n"));

        when(graphStore.findJobs(isNull(), eq("JUNIOR"), isNull(), eq(24), anyInt())).thenReturn(List.of());
        when(graphStore.getSkillGraph(anyInt(), eq(2L), eq("JUNIOR"), isNull(), eq(24), eq(false)))
                .thenReturn(new SkillGraphResponse(
                        List.of(new SkillCountView("java", 12), new SkillCountView("docker", 8)),
                        List.of(new SkillGraphEdge("docker", "java", 6))
                ));

        mockMvc.perform(get("/api/export/snapshot")
                        .param("minWeight", "2")
                        .param("seniority", "JUNIOR")
                        .param("hoursOld", "24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.totalJobs").value(0))
                .andExpect(jsonPath("$.summary.totalSkills").value(2))
                .andExpect(jsonPath("$.summary.totalEdges").value(1))
                .andExpect(jsonPath("$.coOccurrences[0].weight").value(6));
    }
}
