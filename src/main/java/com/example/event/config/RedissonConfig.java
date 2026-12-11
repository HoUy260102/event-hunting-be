package com.example.event.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedissonConfig {

    @Value("${redis.host}")
    private String host;

    @Value("${redis.port}")
    private int port;

    @Value("${redis.password:}")
    private String password;

    @Value("${redis.ssl:false}")
    private boolean ssl;

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient() {
        Config config = new Config();
        boolean useSsl = ssl || (host != null && host.contains("upstash"));
        String scheme = useSsl ? "rediss://" : "redis://";
        String address = scheme + host + ":" + port;

        SingleServerConfig serverConfig = config.useSingleServer()
                .setAddress(address)
                .setConnectTimeout(10000)
                .setTimeout(10000)
                .setConnectionMinimumIdleSize(2)
                .setConnectionPoolSize(8);

        if (password != null && !password.trim().isEmpty()) {
            serverConfig.setPassword(password.trim());
        }

        return Redisson.create(config);
    }
}
