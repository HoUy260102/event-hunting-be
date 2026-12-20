package com.example.event.util;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Component
public class ReservationCodeGenerator {
    // Bảng chữ cái loại bỏ các ký tự dễ nhầm lẫn (0, 1, O, I)
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int SUFFIX_LENGTH = 6;
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyMMdd");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public String generateCode() {
        return generateCodeForDate(LocalDate.now(VN_ZONE), 0L);
    }

    /**
     * Sinh mã đơn hàng theo ngày (yyMMdd + 6 ký tự ngẫu nhiên, tổng 12 ký tự).
     */
    public String generateCodeForDate(LocalDate date, long sequence) {
        LocalDate targetDate = date != null ? date : LocalDate.now(VN_ZONE);
        StringBuilder code = new StringBuilder(6 + SUFFIX_LENGTH);
        code.append(targetDate.format(DATE_FORMATTER));
        for (int i = 0; i < SUFFIX_LENGTH; i++) {
            code.append(ALPHABET.charAt(SECURE_RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
