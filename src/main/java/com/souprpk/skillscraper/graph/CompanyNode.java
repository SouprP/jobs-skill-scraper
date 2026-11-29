package com.souprpk.skillscraper.graph;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.neo4j.core.schema.Id;
import org.springframework.data.neo4j.core.schema.Node;

@Node("Company")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CompanyNode {
    @Id
    private String name;
}
