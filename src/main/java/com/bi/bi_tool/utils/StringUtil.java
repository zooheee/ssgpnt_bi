package com.bi.bi_tool.utils;

import lombok.extern.slf4j.Slf4j;

@Slf4j
public class StringUtil {

    public static String charEncode(byte[] s, String enc) {
        try {
            return new String(s, enc);
        } catch (Exception exception) {
            return null;
        }
    }

    public static String charEncode(String s, String enc, String dec) {
        try {
            return new String(s.getBytes(enc), dec);
        } catch (Exception exception) {
            return null;
        }
    }
}
