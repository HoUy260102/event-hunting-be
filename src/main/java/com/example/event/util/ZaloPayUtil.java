package com.example.event.util;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

@Component
public class ZaloPayUtil {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter APP_TRANS_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyMMdd");

    public String hmacSHA256(String key, String data) {
        try {
            if (key == null || data == null) {
                return "";
            }
            Mac hmac256 = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKey = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            hmac256.init(secretKey);
            byte[] result = hmac256.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(2 * result.length);
            for (byte b : result) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception ex) {
            return "";
        }
    }

    public boolean isValidMac(String expectedMac, String actualMac) {
        if (expectedMac == null || expectedMac.isBlank()
                || actualMac == null || actualMac.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                expectedMac.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                actualMac.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    public String buildCreateMacInput(
            int appId,
            String appTransId,
            String appUser,
            long amount,
            long appTime,
            String embedData,
            String item) {
        return appId + "|" + appTransId + "|" + appUser + "|" + amount + "|" + appTime + "|" + embedData + "|" + item;
    }

    public String buildRedirectChecksumInput(
            String appId,
            String appTransId,
            String pmcId,
            String bankCode,
            String amount,
            String discountAmount,
            String status) {
        return appId + "|" + appTransId + "|" + pmcId + "|" + bankCode + "|" + amount + "|" + discountAmount + "|" + status;
    }

    public String generateAppTransId(LocalDateTime now) {
        String datePrefix = now.atZone(ZoneId.systemDefault())
                .withZoneSameInstant(VN_ZONE)
                .format(APP_TRANS_DATE_FORMATTER);
        String randomSuffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return datePrefix + "_" + randomSuffix;
    }
}
