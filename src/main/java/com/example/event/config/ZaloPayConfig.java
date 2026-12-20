package com.example.event.config;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

@Configuration
@Getter
public class ZaloPayConfig {
    @Value("${zalopay.app-id:}")
    private String appId;

    @Value("${zalopay.key1:}")
    private String key1;

    @Value("${zalopay.key2:}")
    private String key2;

    @Value("${zalopay.endpoint:https://sb-openapi.zalopay.vn/v2/create}")
    private String endpoint;

    @Value("${zalopay.redirect-url:http://localhost:8080/api/v1/payments/zalopay-callback}")
    private String redirectUrl;

    @Value("${zalopay.preferred-payment-method:}")
    private String preferredPaymentMethod;
}
