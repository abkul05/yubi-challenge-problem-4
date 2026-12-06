package com.vachan.auditor.engine;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic adversarial text normaliser producing two aligned views:
 * {@code lex} (obfuscation-folded text) and {@code digits} (collapsed spoken + numeric digits).
 */
public final class TextNormalizer {
    public record NormalizedText(String lex, String digits) {}

    private static final int CACHE_LIMIT = 16_384;
    private static final Map<String, NormalizedText> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, NormalizedText> eldest) {
                    return size() > CACHE_LIMIT;
                }
            }
    );

    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF\\u00AD\\u034F\\u061C\\u180E\\p{Cf}]");
    private static final Pattern COMBINING = Pattern.compile("\\p{M}+");
    private static final Pattern APOSTROPHES = Pattern.compile("['’‘`]");
    private static final Pattern NON_DECIMAL_DOT = Pattern.compile("(?<!\\d)\\.(?!\\d)");
    private static final Pattern NON_WORD_OR_SPACE = Pattern.compile("[^\\w\\s.]");
    private static final Pattern FILLERS = Pattern.compile("\\b(?:uh+|um+|erm|hmm+|ah+)\\b");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern LEET_WORD = Pattern.compile("^[a-z0-9]+$");
    private static final Pattern PAN_LIKE = Pattern.compile("^[a-z]{5}\\d{4}[a-z]$");
    private static final Pattern ORDINAL = Pattern.compile("^\\d+(?:st|nd|rd|th)$");
    private static final Pattern REDACT_PAN = Pattern.compile("(?i)(?<![A-Z0-9])[A-Z]{5}\\d{4}[A-Z](?![A-Z0-9])");
    // A digit run: digits joined by spaces, dots or dashes. Only a character class repeats,
    // which java.util.regex runs as a loop; a repeated group recurses per repetition and
    // overflowed the stack on 10k-character inputs. Runs with fewer than 3 digits are kept.
    private static final Pattern REDACT_DIGITS = Pattern.compile("(?<!\\d)\\d[\\d\\s.\\-]*\\d(?!\\d)");
    private static final Pattern DIGIT_SEP = Pattern.compile("(?<=\\d)[\\s.\\-]+(?=\\d)");

    private static final Map<Character, Character> CONFUSABLES = buildConfusables();
    private static final Map<String, Integer> UNITS = buildUnits();
    private static final Map<String, Integer> TENS = buildTens();
    private static final Set<String> REPEATERS = Set.of("double", "triple");

    private TextNormalizer() {}

    public static NormalizedText normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return new NormalizedText("", "");
        }
        NormalizedText cached = CACHE.get(raw);
        if (cached != null) {
            return cached;
        }
        NormalizedText computed = compute(raw);
        CACHE.put(raw, computed);
        return computed;
    }

    private static NormalizedText compute(String raw) {
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = INVISIBLE.matcher(s).replaceAll("");
        s = foldConfusables(s);
        s = Normalizer.normalize(s, Normalizer.Form.NFKD);
        s = COMBINING.matcher(s).replaceAll("");
        s = s.toLowerCase(Locale.ROOT);
        s = APOSTROPHES.matcher(s).replaceAll("");

        // Map common symbol substitutions cleanly
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '@' -> sb.append('a');
                case '$' -> sb.append('s');
                case '!' -> sb.append('i');
                case '|' -> sb.append('i');
                case '€' -> sb.append('e');
                case '%' -> sb.append(" percent ");
                case '&' -> sb.append(" and ");
                case '-', '_', '/', ',' -> sb.append(' ');
                default -> sb.append(c);
            }
        }
        s = sb.toString();
        s = NON_DECIMAL_DOT.matcher(s).replaceAll(" ");
        s = NON_WORD_OR_SPACE.matcher(s).replaceAll(" ");
        s = FILLERS.matcher(s).replaceAll(" ");
        s = SPACES.matcher(s).replaceAll(" ").trim();
        s = s.replace("per cent", "percent");

        // Rejoin spaced-out words/acronyms like "g u a r a n t e e d" or "o t p"
        s = rejoinSpacedLetters(s);

        // Fold leetspeak tokens & convert spoken number phrases into digits
        String[] rawTokens = s.isEmpty() ? new String[0] : s.split(" ");
        List<String> lexTokens = new ArrayList<>(rawTokens.length);
        for (String tok : rawTokens) {
            if (!tok.isEmpty()) {
                lexTokens.add(foldLeetToken(tok));
            }
        }

        List<String> spokenFolded = convertSpokenNumbers(lexTokens);
        String lex = String.join(" ", spokenFolded);
        lex = SPACES.matcher(lex).replaceAll(" ").trim();

        String digitsView = DIGIT_SEP.matcher(lex).replaceAll("");
        return new NormalizedText(lex, digitsView);
    }

    /** Redacts PANs and multi-digit sequences before storing snippets or logs. */
    public static String redact(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String r = REDACT_PAN.matcher(raw).replaceAll("[PAN]");
        Matcher digits = REDACT_DIGITS.matcher(r);
        StringBuilder sb = new StringBuilder(r.length());
        while (digits.find()) {
            String run = digits.group();
            int count = 0;
            for (int i = 0; i < run.length(); i++) {
                if (Character.isDigit(run.charAt(i))) {
                    count++;
                }
            }
            digits.appendReplacement(sb, count >= 3 ? "[NUM]" : Matcher.quoteReplacement(run));
        }
        digits.appendTail(sb);
        r = sb.toString();
        if (r.length() > 160) {
            return r.substring(0, 159) + "…";
        }
        return r;
    }

    /**
     * Joins runs of three or more single-character tokens ("g u a r a n t e e d")
     * when at least 60% of them are letters. A token scan rather than a regex: the
     * equivalent pattern repeats a group and overflowed the stack on long inputs.
     */
    private static String rejoinSpacedLetters(String s) {
        int n = s.length();
        StringBuilder out = new StringBuilder(n);
        int copied = 0;
        int i = 0;
        int runStart = -1;
        int runEnd = -1;
        int runLen = 0;
        int runAlpha = 0;
        StringBuilder joined = new StringBuilder();
        while (i <= n) {
            int tokStart = i;
            while (i < n && !isRegexSpace(s.charAt(i))) {
                i++;
            }
            int tokEnd = i;
            boolean single = tokEnd - tokStart == 1 && isRunChar(s.charAt(tokStart));
            if (single) {
                if (runLen == 0) {
                    runStart = tokStart;
                    joined.setLength(0);
                    runAlpha = 0;
                }
                char c = s.charAt(tokStart);
                joined.append(c);
                runLen++;
                runEnd = tokEnd;
                if (c >= 'a' && c <= 'z') {
                    runAlpha++;
                }
            }
            boolean atEnd = i >= n;
            if ((!single || atEnd) && runLen > 0) {
                if (runLen >= 3 && (double) runAlpha / runLen >= 0.6) {
                    out.append(s, copied, runStart).append(joined);
                    copied = runEnd;
                }
                runLen = 0;
            }
            if (atEnd) {
                break;
            }
            while (i < n && isRegexSpace(s.charAt(i))) {
                i++;
            }
            if (i >= n) {
                if (runLen > 0 && runLen >= 3 && (double) runAlpha / runLen >= 0.6) {
                    out.append(s, copied, runStart).append(joined);
                    copied = runEnd;
                }
                break;
            }
        }
        out.append(s, copied, n);
        return out.toString();
    }

    /** The characters {@code \\s} matches without UNICODE_CHARACTER_CLASS. */
    private static boolean isRegexSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static boolean isRunChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static String foldLeetToken(String tok) {
        if (!LEET_WORD.matcher(tok).matches()
                || ORDINAL.matcher(tok).matches()
                || PAN_LIKE.matcher(tok).matches()) {
            return tok;
        }
        boolean hasAlpha = false;
        boolean hasLeetDigit = false;
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            if (c >= 'a' && c <= 'z') {
                hasAlpha = true;
            } else if ("01345789".indexOf(c) >= 0) {
                hasLeetDigit = true;
            }
        }
        if (!hasAlpha || !hasLeetDigit) {
            return tok;
        }
        StringBuilder out = new StringBuilder(tok.length());
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            out.append(switch (c) {
                case '0' -> 'o';
                case '1' -> 'i';
                case '3' -> 'e';
                case '4' -> 'a';
                case '5' -> 's';
                case '7' -> 't';
                case '8' -> 'b';
                case '9' -> 'g';
                default -> c;
            });
        }
        return out.toString();
    }

    private static List<String> convertSpokenNumbers(List<String> tokens) {
        List<String> out = new ArrayList<>(tokens.size());
        int i = 0;
        while (i < tokens.size()) {
            String tok = tokens.get(i);
            if (isNumericWordStart(tokens, i)) {
                ParsedNumber pn = parseNumberRun(tokens, i);
                if (pn != null) {
                    out.add(pn.value());
                    i = pn.nextIdx();
                    continue;
                }
            }
            out.add(tok);
            i++;
        }
        return out;
    }

    private record ParsedNumber(String value, int nextIdx) {}

    private static boolean isNumericWordStart(List<String> tokens, int idx) {
        String t = tokens.get(idx);
        if (UNITS.containsKey(t) || TENS.containsKey(t)) {
            return true;
        }
        if (REPEATERS.contains(t) && idx + 1 < tokens.size() && isSingleSpokenDigitOrOh(tokens.get(idx + 1))) {
            return true;
        }
        if ("oh".equals(t) && idx + 1 < tokens.size() && (isSingleSpokenDigitOrOh(tokens.get(idx + 1)) || isRawDigits(tokens.get(idx + 1)))) {
            return true;
        }
        return false;
    }

    private static boolean isSingleSpokenDigitOrOh(String t) {
        Integer v = UNITS.get(t);
        return (v != null && v < 10) || "oh".equals(t);
    }

    private static boolean isRawDigits(String t) {
        if (t.isEmpty()) {
            return false;
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static ParsedNumber parseNumberRun(List<String> tokens, int start) {
        // Distinguish decimal/compound numbers ("eighteen point five", "one hundred twenty")
        // from sequential spoken digits ("four five double zero ...")
        int i = start;
        StringBuilder digitSeq = new StringBuilder();
        boolean sawCompound = false;

        // First scan if it contains scales ("hundred", "thousand", "lakh", "crore") or "point" or compound tens+units
        int j = start;
        while (j < tokens.size()) {
            String t = tokens.get(j);
            if ("hundred".equals(t) || "thousand".equals(t) || "lakh".equals(t) || "crore".equals(t) || "point".equals(t)) {
                sawCompound = true;
                break;
            }
            if (TENS.containsKey(t)) {
                sawCompound = true;
                break;
            }
            Integer u = UNITS.get(t);
            if (u != null && u >= 10) {
                sawCompound = true;
                break;
            }
            if (isSingleSpokenDigitOrOh(t) || (REPEATERS.contains(t) && j + 1 < tokens.size() && isSingleSpokenDigitOrOh(tokens.get(j + 1)))) {
                if (REPEATERS.contains(t)) {
                    j += 2;
                } else {
                    j += 1;
                }
                continue;
            }
            if (isRawDigits(t) && j > start) {
                j += 1;
                continue;
            }
            break;
        }

        if (!sawCompound && j > start) {
            // Pure sequence of single digits / repeaters / "oh"
            while (i < j) {
                String t = tokens.get(i);
                if (REPEATERS.contains(t)) {
                    int rep = "double".equals(t) ? 2 : 3;
                    int d = singleDigitVal(tokens.get(i + 1));
                    for (int r = 0; r < rep; r++) {
                        digitSeq.append(d);
                    }
                    i += 2;
                } else if (isRawDigits(t)) {
                    digitSeq.append(t);
                    i++;
                } else {
                    digitSeq.append(singleDigitVal(t));
                    i++;
                }
            }
            // Preserve standalone "one" / "zero" in idioms ("one time password", "zero risk")
            // unless followed by numeric context like "percent" / "point".
            if (j == start + 1) {
                String only = tokens.get(start);
                if ("one".equals(only) || "zero".equals(only)) {
                    String next = (start + 1 < tokens.size()) ? tokens.get(start + 1) : "";
                    if (!"percent".equals(next) && !"per".equals(next) && !"point".equals(next)) {
                        return null;
                    }
                }
            }
            return new ParsedNumber(digitSeq.toString(), i);
        }

        // Compound / decimal parse (up to scale words & optional "point" + fractional digits)
        long current = 0;
        long total = 0;
        boolean parsedAny = false;
        while (i < tokens.size()) {
            String t = tokens.get(i);
            if ("and".equals(t) && parsedAny && i + 1 < tokens.size() && (UNITS.containsKey(tokens.get(i + 1)) || TENS.containsKey(tokens.get(i + 1)))) {
                i++;
                continue;
            }
            if ("point".equals(t) && parsedAny) {
                long intPart = total + current;
                i++;
                StringBuilder frac = new StringBuilder();
                while (i < tokens.size()) {
                    String ft = tokens.get(i);
                    if (isSingleSpokenDigitOrOh(ft)) {
                        frac.append(singleDigitVal(ft));
                        i++;
                    } else if (isRawDigits(ft)) {
                        frac.append(ft);
                        i++;
                    } else {
                        break;
                    }
                }
                if (frac.isEmpty()) {
                    return new ParsedNumber(Long.toString(intPart), i - 1);
                }
                return new ParsedNumber(intPart + "." + frac, i);
            }
            Integer u = UNITS.get(t);
            if (u != null) {
                current += u;
                parsedAny = true;
                i++;
                continue;
            }
            Integer ten = TENS.get(t);
            if (ten != null) {
                current += ten;
                parsedAny = true;
                i++;
                continue;
            }
            if ("hundred".equals(t) && parsedAny) {
                current = (current == 0 ? 1 : current) * 100L;
                i++;
                continue;
            }
            long scale = switch (t) {
                case "thousand" -> 1_000L;
                case "lakh" -> 100_000L;
                case "crore" -> 10_000_000L;
                default -> 0L;
            };
            if (scale > 0L && parsedAny) {
                total += (current == 0 ? 1 : current) * scale;
                current = 0;
                i++;
                continue;
            }
            break;
        }
        if (!parsedAny) {
            return null;
        }
        return new ParsedNumber(Long.toString(total + current), i);
    }

    private static int singleDigitVal(String t) {
        if ("oh".equals(t)) {
            return 0;
        }
        return UNITS.getOrDefault(t, 0);
    }

    private static String foldConfusables(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(CONFUSABLES.getOrDefault(c, c));
        }
        return sb.toString();
    }

    private static Map<Character, Character> buildConfusables() {
        Map<Character, Character> m = new HashMap<>();
        // Cyrillic homoglyphs
        m.put('а', 'a'); m.put('А', 'A');
        m.put('е', 'e'); m.put('Е', 'E');
        m.put('о', 'o'); m.put('О', 'O');
        m.put('р', 'p'); m.put('Р', 'P');
        m.put('с', 'c'); m.put('С', 'C');
        m.put('х', 'x'); m.put('Х', 'X');
        m.put('у', 'y'); m.put('У', 'Y');
        m.put('і', 'i'); m.put('І', 'I');
        m.put('ј', 'j'); m.put('Ј', 'J');
        m.put('ѕ', 's'); m.put('Ѕ', 'S');
        m.put('һ', 'h'); m.put('Н', 'H');
        m.put('к', 'k'); m.put('К', 'K');
        m.put('м', 'm'); m.put('М', 'M');
        m.put('т', 't'); m.put('Т', 'T');
        m.put('в', 'b'); m.put('В', 'B');
        // Greek homoglyphs
        m.put('α', 'a'); m.put('Α', 'A');
        m.put('β', 'b'); m.put('Β', 'B');
        m.put('ε', 'e'); m.put('Ε', 'E');
        m.put('ο', 'o'); m.put('Ο', 'O');
        m.put('ρ', 'p'); m.put('Ρ', 'P');
        m.put('τ', 't'); m.put('Τ', 'T');
        m.put('ν', 'v'); m.put('Ν', 'N');
        m.put('κ', 'k'); m.put('Κ', 'K');
        m.put('χ', 'x'); m.put('Χ', 'X');
        m.put('ι', 'i'); m.put('Ι', 'I');
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Integer> buildUnits() {
        Map<String, Integer> m = new HashMap<>();
        m.put("zero", 0); m.put("one", 1); m.put("two", 2); m.put("three", 3);
        m.put("four", 4); m.put("five", 5); m.put("six", 6); m.put("seven", 7);
        m.put("eight", 8); m.put("nine", 9); m.put("ten", 10); m.put("eleven", 11);
        m.put("twelve", 12); m.put("thirteen", 13); m.put("fourteen", 14);
        m.put("fifteen", 15); m.put("sixteen", 16); m.put("seventeen", 17);
        m.put("eighteen", 18); m.put("nineteen", 19);
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Integer> buildTens() {
        Map<String, Integer> m = new HashMap<>();
        m.put("twenty", 20); m.put("thirty", 30); m.put("forty", 40);
        m.put("fifty", 50); m.put("sixty", 60); m.put("seventy", 70);
        m.put("eighty", 80); m.put("ninety", 90);
        return Collections.unmodifiableMap(m);
    }
}
