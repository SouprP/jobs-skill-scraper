package com.souprpk.skillscraper;

import com.souprpk.skillscraper.proxy.ProxyNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class SkillScraperApplicationTests {

    @Test
    void proxyNodeParsesPlainAndAuthenticatedFormats() {
        Optional<ProxyNode> plain = ProxyNode.parse("127.0.0.1:8080");
        assertThat(plain).isPresent();
        assertThat(plain.get().host()).isEqualTo("127.0.0.1");
        assertThat(plain.get().port()).isEqualTo(8080);
        assertThat(plain.get().hasCredentials()).isFalse();
        assertThat(plain.get().toRedisValue()).isEqualTo("127.0.0.1:8080");

        Optional<ProxyNode> auth = ProxyNode.parse("http://user:s3cr3t@10.0.0.5:3128");
        assertThat(auth).isPresent();
        assertThat(auth.get().host()).isEqualTo("10.0.0.5");
        assertThat(auth.get().port()).isEqualTo(3128);
        assertThat(auth.get().username()).isEqualTo("user");
        assertThat(auth.get().password()).isEqualTo("s3cr3t");
        assertThat(auth.get().hasCredentials()).isTrue();
        assertThat(auth.get().address()).isEqualTo("10.0.0.5:3128");
        assertThat(auth.get().toRedisValue()).isEqualTo("user:s3cr3t@10.0.0.5:3128");

        assertThat(ProxyNode.parse("not-a-proxy")).isEmpty();
        assertThat(ProxyNode.parse("127.0.0.1:99999")).isEmpty();
    }

    @Test
    void proxyNodeParseLinesHandlesMixedFeedsCommentsAndDeduplication() {
        String rawFeed = """
                # Free HTTP proxy list
                // another comment
                ; ini comment

                185.199.229.156:7492
                http://185.199.228.220:7300/
                https://45.155.68.129:8133 # fast EU node
                http://alice:secret@10.0.0.8:8080 extra_metadata
                socks5://192.168.1.1:1080
                185.199.229.156:7492
                invalid_entry
                """;

        List<ProxyNode> parsed = ProxyNode.parseLines(rawFeed);

        assertThat(parsed).hasSize(4);
        assertThat(parsed.get(0).address()).isEqualTo("185.199.229.156:7492");
        assertThat(parsed.get(1).address()).isEqualTo("185.199.228.220:7300");
        assertThat(parsed.get(2).address()).isEqualTo("45.155.68.129:8133");
        assertThat(parsed.get(3).address()).isEqualTo("10.0.0.8:8080");
        assertThat(parsed.get(3).toRedisValue()).isEqualTo("alice:secret@10.0.0.8:8080");
    }
}
