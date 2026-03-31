package com.bi.bi_tool.common;

import java.nio.charset.StandardCharsets;

public class EncodingUtils {

    /**
     * Oracle US7ASCII 환경에서 ISO-8859-1로 잘못 읽어온 문자열을 MS949로 변환합니다.
     */
    public static String convertUs7AsciiToMs949(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }

        try {
            // 1. 드라이버가 US7ASCII(7bit) 데이터를 가져올 때 8비트 손실을 막기 위해
            // 가장 원본 바이트에 가까운 ISO-8859-1로 추출합니다.
            byte[] bytes = raw.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);

            // 2. 추출된 바이트를 실제 데이터 형식인 EUC-KR로 해석합니다.
            return new String(bytes, "EUC-KR");
        } catch (Exception e) {
            return raw;
        }
    }
}
