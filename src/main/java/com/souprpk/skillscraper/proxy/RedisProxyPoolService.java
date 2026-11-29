package com.souprpk.skillscraper.proxy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tomcat.util.threads.VirtualThreadExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

@Service
@Slf4j
@RequiredArgsConstructor
public class RedisProxyPoolService {
    private final StringRedisTemplate redisTemplate;
    private static final String PROXY_ZSET_KEY = "proxy:pool:alive";

    // private static final String PROXY_LIST = "https://raw.githubusercontent.com/stormsia/proxy-list/main/http.txt";
    private static final String PROXY_LIST = "https://api.proxyscrape.com/v4/free-proxy-list/get?protocol=http&timeout=10000&country=all&ssl=yes&anonymity=all&limit=2000&request=displayproxies";
    private static final int HTTP_TIMEOUT = 5;

    @Scheduled(fixedRate = (30 * 60 * 1000))
    public void refreshProxyPool(){
        List<ProxyNode> proxies = fetchPublicProxyList();

        try(var executor = Executors.newVirtualThreadPerTaskExecutor()){
            proxies.forEach(proxy -> executor.submit(() -> validateAndStore(proxy)));
        }

        // redisTemplate.opsForZSet().rangeWithScores(PROXY_ZSET_KEY, 0, -1).forEach(
        //         tuple -> System.out.println(tuple.getValue() + ",    score:    " + tuple.getScore())
        // );
    }

    private List<ProxyNode> fetchPublicProxyList(){
        Set<ProxyNode> proxies = new HashSet<>();

        try{
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(PROXY_LIST))
                    .timeout(Duration.ofSeconds(HTTP_TIMEOUT))
                    .GET()
                    .build();

            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if(response.statusCode() != 200 )
                throw new IllegalStateException("Could not fetch proxies list!");

            for(String line : response.body().split("\\R")){
                line = line.strip();
                if(line.isEmpty())
                    continue;

                URI uri = URI.create("https://" + line);
                proxies.add(new ProxyNode(uri.getHost(), uri.getPort()));
                // System.out.println(line);
            }
        }catch (Exception ignored) {
            ignored.printStackTrace();
        }

        return proxies.stream().toList();
    }

    private void validateAndStore(ProxyNode proxy){
        long start = System.currentTimeMillis();

        try {
            HttpClient client = HttpClient.newBuilder()
                    .proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())))
                    .connectTimeout(Duration.ofSeconds(HTTP_TIMEOUT))
                    .build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://httpbin.org/ip"))
                    .timeout(Duration.ofSeconds(HTTP_TIMEOUT))
                    .GET().build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if(response.statusCode() == 200){
                long latency = System.currentTimeMillis() - start;

                // save proxy to redis ZSET with latency as a score
                redisTemplate.opsForZSet().add(PROXY_ZSET_KEY, proxy.toRedisValue(), latency);
            }
        }catch (Exception ignored){
            removeProxy(proxy);
        }
    }

    public ProxyNode getRandomAvailableProxy(){
        Set<String> fastest = redisTemplate.opsForZSet().range(PROXY_ZSET_KEY, 0, 10);
        if(fastest == null || fastest.isEmpty())
            throw new IllegalStateException("No alive proxies in Redis proxy pool!");

        int index = ThreadLocalRandom.current().nextInt(fastest.size());
        String chosen = fastest.stream().toList().get(index);

        return ProxyNode.fromRedisValue(chosen);
    }

    public void removeProxy(ProxyNode proxy){
        redisTemplate.opsForZSet().remove(PROXY_ZSET_KEY, proxy.toRedisValue());
    }

}
