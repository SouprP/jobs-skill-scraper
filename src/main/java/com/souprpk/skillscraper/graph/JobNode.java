package com.souprpk.skillscraper.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.neo4j.core.schema.Id;
import org.springframework.data.neo4j.core.schema.Node;
import org.springframework.data.neo4j.core.schema.Relationship;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

@Node("Job")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JobNode {
    @Id
    private String hashId;

    private String title;
    private String location;
    private String url;
    private String source;
    private Instant scrapedAt;

    @Relationship(type = "POSTED", direction = Relationship.Direction.INCOMING)
    private CompanyNode company;

    @Relationship(type = "REQUIRES", direction = Relationship.Direction.OUTGOING)
    @Builder.Default
    private Set<SkillNode> skills = new HashSet<>();
}
