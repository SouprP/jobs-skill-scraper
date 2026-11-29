package com.souprpk.skillscraper.repositories;

import com.souprpk.skillscraper.graph.JobNode;
import org.springframework.data.neo4j.repository.Neo4jRepository;
import org.springframework.data.neo4j.repository.query.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Set;

@Repository
public interface JobRepository extends Neo4jRepository<JobNode, String> {
    List<JobNode> findBySkillsIdOrderByScrapedAtDesc(String skillId);

    @Query("""
            MERGE (c:Company {name: $company})
            MERGE (j:Job {hashId: $jobHash})
            ON CREATE SET
                j.title = $title,
                j.location = $location,
                j.url = $url,
                j.source = $source,
                j.scrapedAt = datetime()
            MERGE (c)-[:POSTED]->(j)

            WITH j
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
            ON MATCH SET r.weight = r.weight + 1
            """)
    void upsertJobWithSkills(
            @Param("jobHash") String jobHash,
            @Param("company") String company,
            @Param("title") String title,
            @Param("location") String location,
            @Param("url") String url,
            @Param("source") String source,
            @Param("skills") Set<String> skills
    );
}
