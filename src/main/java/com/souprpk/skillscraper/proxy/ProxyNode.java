package com.souprpk.skillscraper.proxy;

import lombok.NonNull;

public record ProxyNode (String host, int port){
    public String toRedisValue() {
        return host + ":" + port;
    }

    public static ProxyNode fromRedisValue(@NonNull String val){
        String[] parts = val.split(":");
        return new ProxyNode(parts[0], Integer.parseInt(parts[1]));
    }
}
