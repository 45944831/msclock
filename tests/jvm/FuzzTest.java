import com.wb.msclock.TimeMath;

import java.util.Random;

/**
 * B2 协议解析 fuzz：对 parseMsTimestamp / parseHttpDate 注入随机与畸形输入，
 * 断言「不抛异常 + 返回值在合法域内」。确定性种子保证可复现。
 *
 * 不依赖 Android SDK / JUnit，任何 JDK 8+ 均可运行。
 */
public class FuzzTest {
    static int pass, fail;

    static void check(String name, boolean cond) {
        if (cond) { pass++; } else { fail++; System.out.println("  FAIL " + name); }
    }

    /** parseMsTimestamp：要么返回 null，要么返回 10~16 位非负毫秒数。 */
    static void fuzzMsTimestamp() {
        Random r = new Random(20261207L);
        char[] alphabet = "0123456789\"{}:,t \t\nabcXYZ.-".toCharArray();
        for (int i = 0; i < 20000; i++) {
            int len = r.nextInt(80);
            StringBuilder sb = new StringBuilder(len);
            for (int j = 0; j < len; j++) sb.append(alphabet[r.nextInt(alphabet.length)]);
            String input = sb.toString();
            Long v = null;
            try {
                v = TimeMath.parseMsTimestamp(input);
            } catch (Throwable t) {
                check("parseMsTimestamp 不得抛异常 on " + abbrev(input), false);
                continue;
            }
            if (v != null) {
                String s = String.valueOf(v);
                check("parseMsTimestamp 值域 " + abbrev(input),
                        v >= 0 && s.length() >= 10 && s.length() <= 16);
            } else {
                pass++;
            }
        }
        // 结构化畸形：数字超长、负号、指数、嵌套引号
        String[] edge = {
            "{\"t\":\"" + new String(new char[20]).replace('\0', '9') + "\"}",
            "{\"t\":-1234567890123}", "{\"t\":1.234e12}",
            "{\"t\":\"1234567890123\"", "{\"tt\":\"1234567890123\"}",
            "{\"t\":\" 1234567890123\"}", "{\"t\":\"1234567890123 \"}"
        };
        for (String s : edge) {
            try {
                Long v = TimeMath.parseMsTimestamp(s);
                check("畸形输入值域 " + abbrev(s), v == null || (v >= 0 && String.valueOf(v).length() >= 10));
            } catch (Throwable t) {
                check("畸形输入不抛异常 " + abbrev(s), false);
            }
        }
    }

    /** parseHttpDate：要么 -1，要么是合法 epoch ms（正数且量级合理）。 */
    static void fuzzHttpDate() {
        Random r = new Random(20261208L);
        char[] alphabet = "MonTueWedThuFriSatSun, 0123456789JanFebMarAprMayJunJulAugSepOctNovDecGMT:+xyz".toCharArray();
        for (int i = 0; i < 20000; i++) {
            int len = r.nextInt(50);
            StringBuilder sb = new StringBuilder(len);
            for (int j = 0; j < len; j++) sb.append(alphabet[r.nextInt(alphabet.length)]);
            String input = sb.toString();
            long v;
            try {
                v = TimeMath.parseHttpDate(input);
            } catch (Throwable t) {
                check("parseHttpDate 不得抛异常 on " + abbrev(input), false);
                continue;
            }
            check("parseHttpDate 值域 " + abbrev(input), v == -1 || (v > 0 && v < 100L * 365L * 24 * 3600 * 1000));
        }
        check("null 返回 -1", TimeMath.parseHttpDate(null) == -1);
        check("空串返回 -1", TimeMath.parseHttpDate("") == -1);
    }

    static String abbrev(String s) {
        if (s == null) return "null";
        return s.length() <= 24 ? s : s.substring(0, 24) + "...";
    }

    public static void main(String[] args) {
        System.out.println("== FuzzTest: 协议解析 fuzz (确定性种子，B2 标识) ==");
        fuzzMsTimestamp();
        fuzzHttpDate();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed (fuzz cases counted)");
        if (fail > 0) System.exit(1);
    }
}
