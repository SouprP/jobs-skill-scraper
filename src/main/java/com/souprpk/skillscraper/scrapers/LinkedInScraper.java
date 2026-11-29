package com.souprpk.skillscraper.scrapers;

import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.proxy.ProxyNode;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class LinkedInScraper implements JobScraperStrategy {
    private final RedisProxyPoolService proxyPool;

    private static final int MAX_PROXY_RETRIES = 4;
    private static final int MAX_PAGES = 2;

    @Override
    public String getSourceName() {
        return "LinkedIn";
    }

    @Override
    @Retry(name = "scraperRetry")
    public List<JobPosting> scrapeJobs(String keyword, String location) {
        List<JobPosting> results = new ArrayList<>();
        int startOffset = 0;

        for(int page = 0; page < MAX_PAGES; page++){
            String searchUrl = String.format(
                    "https://www.linkedin.com/jobs-guest/jobs/api/seeMoreJobPostings/search?keywords=%s&location=%s&f_TPR=r86400&f_E=1,2&start=0",
                    URLEncoder.encode(keyword, StandardCharsets.UTF_8),
                    URLEncoder.encode(location, StandardCharsets.UTF_8)
            );

            String searchHtml = fetchHtmlWithProxy(searchUrl);
            Document doc = Jsoup.parse(searchHtml);
            Elements jobCards = doc.select("div.job-search-card");

            for (Element card : jobCards) {
                try {
                    String urn = card.attr("data-entity-urn");
                    if (urn.isEmpty()) continue;
                    String jobId = urn.substring(urn.lastIndexOf(":") + 1);

                    String title = card.select("h3.base-search-card__title").text().trim();
                    String company = card.select("h4.base-search-card__subtitle").text().trim();
                    String jobLocation = card.select("span.job-search-card__location").text().trim();

                    String rawUrl = card.select("a.base-card__full-link").attr("href");
                    String cleanUrl = rawUrl.split("\\?")[0];

                    String descriptionText = fetchJobDescription(jobId);

                    if (descriptionText != null && !descriptionText.isBlank()) {
                        JobPosting posting = new JobPosting(
                                jobId,
                                getSourceName(),
                                company,
                                title,
                                jobLocation,
                                cleanUrl,
                                descriptionText
                        );
                        results.add(posting);
                        log.info("Scraped LinkedIn Job: [{}] at [{}]", title, company);
                    }

                } catch (Exception e) {
                    log.warn("Failed to parse individual job card, skipping to next: {}", e.getMessage());
                }

            }

            startOffset += jobCards.size();
        }

        return results;
    }

    public String fetchJobDescription(String jobId){
        String detailUrl = "https://www.linkedin.com/jobs-guest/jobs/api/jobPosting/" + jobId;
        String detailHtml = fetchHtmlWithProxy(detailUrl);

        Document detailDoc = Jsoup.parse(detailHtml);
        Element descElement = detailDoc.selectFirst("div.show-more-less-html__markup");

        return descElement != null ? descElement.text() : "";
    }

    public String fetchHtmlWithProxy(String url){

        for(int attempt = 0; attempt < MAX_PROXY_RETRIES; attempt++){
            ProxyNode proxy = proxyPool.getRandomAvailableProxy();

            try {
                HttpClient client = HttpClient.newBuilder()
                        .proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())))
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();

                RestClient restClient = RestClient.builder()
                        .requestFactory(new JdkClientHttpRequestFactory(client))
                        .defaultHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                        .build();


                return restClient.get().uri(url).retrieve().body(String.class);
            }
            catch (Exception ex){
                proxyPool.removeProxy(proxy);
                log.warn("Proxy {}:{} failed on attempt {}/{} ({}). Evicting and retrying with new proxy...",
                        proxy.host(), proxy.port(), attempt, MAX_PROXY_RETRIES, ex.getMessage());
            }
        }

        throw new RuntimeException("No alive proxies.");
    }

}
