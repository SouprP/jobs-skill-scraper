package com.souprpk.skillscraper;

import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SkillScraperApplication {

    public static void main(String[] args) {
        SpringApplication.run(SkillScraperApplication.class, args);
    }

}
