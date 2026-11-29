package com.souprpk.skillscraper.repositories;

import com.souprpk.skillscraper.graph.SkillNode;
import org.springframework.data.neo4j.repository.Neo4jRepository;
import org.springframework.data.neo4j.repository.query.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SkillRepository extends Neo4jRepository<SkillNode, String> {
    List<SkillNode> findTop25ByOrderByJobCountDesc();

    @Query("""
            MATCH (s1:Skill {id: $skillId})-[r:CO_OCCURS_WITH]-(s2:Skill)
            RETURN s2
            ORDER BY r.weight DESC
            LIMIT $limit
            """)
    List<SkillNode> findRelatedSkills(@Param("skillId") String skillId, @Param("limit") int limit);
}
