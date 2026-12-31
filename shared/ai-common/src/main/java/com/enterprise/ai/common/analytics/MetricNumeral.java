package com.enterprise.ai.common.analytics;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Unsigned quantities. Consume the entire token before parsing, so malformed input cannot yield a smaller number. */
final class MetricNumeral {
    private MetricNumeral() {}

    private static final String DIGITS = "零一二三四五六七八九";
    private static final String NUMBER = "[0-9" + DIGITS + "十百千万亿]";
    static final Pattern TOKEN = Pattern.compile("(?<!" + NUMBER + "|[.点])" + NUMBER + "++(?:[.点]" + NUMBER
            + "++)?(?![.点]" + NUMBER + ")");

    static String normalize(String input) {
        var text = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c >= '０' && c <= '９') c = (char) ('0' + c - '０');
            text.append(switch (c) {
                case '〇' -> '零';
                case '两' -> '二';
                case '−', '－' -> '-';
                case '＋' -> '+';
                case '．' -> '.';
                case '％' -> '%';
                default -> c;
            });
        }
        return text.toString();
    }

    static BigDecimal parse(String token) {
        int scale = switch (token.charAt(token.length() - 1)) {
            case '万' -> 4;
            case '亿' -> 8;
            default -> 0;
        };
        if (scale != 0) token = token.substring(0, token.length() - 1);
        int point = Math.max(token.indexOf('.'), token.indexOf('点'));
        String whole = point < 0 ? token : token.substring(0, point);
        if (whole.isEmpty() || whole.length() > 40) return null;
        if (point >= 0 && (point + 1 == token.length() || token.length() - point > 21)) return null;
        if (whole.charAt(0) >= '0' && whole.charAt(0) <= '9') {
            for (int i = 1; i < whole.length(); i++) if (!Character.isDigit(whole.charAt(i))) return null;
        } else {
            int parsed = chinese(whole);
            if (parsed < 0) return null;
            whole = Integer.toString(parsed);
        }
        var decimal = new StringBuilder(whole);
        if (point >= 0) {
            decimal.append('.');
            for (int i = point + 1; i < token.length(); i++) {
                char c = token.charAt(i);
                int digit = c >= '0' && c <= '9' ? c - '0' : DIGITS.indexOf(c);
                if (digit < 0) return null;
                decimal.append(digit);
            }
        }
        return new BigDecimal(decimal.toString()).scaleByPowerOfTen(scale);
    }

    // Strictly descending place values. A skipped place needs 零 (一百零二), never guess 一百二.
    private static int chinese(String text) {
        if (text.equals("零")) return 0;
        int result = 0, previous = 10000, digit = -1;
        boolean skipped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int next = DIGITS.indexOf(c);
            if (next >= 0) {
                if (digit >= 0) return -1;
                if (next == 0) {
                    if (result == 0 || skipped || i + 1 == text.length()) return -1;
                    skipped = true;
                } else digit = next;
                continue;
            }
            int place = switch (c) {
                case '千' -> 1000;
                case '百' -> 100;
                case '十' -> 10;
                default -> 0;
            };
            if (i == 0 && place == 10) digit = 1;
            if (digit < 0 || place == 0 || place >= previous || result != 0 && skipped != (place * 10 < previous))
                return -1;
            result += digit * place;
            previous = place;
            digit = -1;
            skipped = false;
        }
        if (digit < 0) return result;
        return result != 0 && skipped != (previous > 10) ? -1 : result + digit;
    }
}
