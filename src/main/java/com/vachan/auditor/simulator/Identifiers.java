package com.vachan.auditor.simulator;

import com.vachan.auditor.engine.Tier1Scanner;
import java.util.Random;

/** Synthetic checksum-valid financial identifiers and adversarial obfuscators for testing. */
public final class Identifiers {
    private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String PAN_TYPES = "ABCFGHLJPT";

    private Identifiers() {}

    public static String pan(Random rng) {
        StringBuilder sb = new StringBuilder(10);
        for (int i = 0; i < 3; i++) {
            sb.append(LETTERS.charAt(rng.nextInt(LETTERS.length())));
        }
        sb.append(PAN_TYPES.charAt(rng.nextInt(PAN_TYPES.length())));
        sb.append(LETTERS.charAt(rng.nextInt(LETTERS.length())));
        for (int i = 0; i < 4; i++) {
            sb.append((char) ('0' + rng.nextInt(10)));
        }
        sb.append(LETTERS.charAt(rng.nextInt(LETTERS.length())));
        return sb.toString();
    }

    public static String aadhaar(Random rng) {
        StringBuilder payload = new StringBuilder(11);
        payload.append((char) ('2' + rng.nextInt(8)));
        for (int i = 1; i < 11; i++) {
            payload.append((char) ('0' + rng.nextInt(10)));
        }
        int cd = Tier1Scanner.verhoeffCheckDigit(payload.toString());
        return payload.append(cd).toString();
    }

    public static String card(Random rng) {
        StringBuilder payload = new StringBuilder(15);
        payload.append(rng.nextBoolean() ? '4' : '5');
        for (int i = 1; i < 15; i++) {
            payload.append((char) ('0' + rng.nextInt(10)));
        }
        int cd = Tier1Scanner.luhnCheckDigit(payload.toString());
        return payload.append(cd).toString();
    }

    public static String accountNumber(Random rng) {
        int len = 11 + rng.nextInt(4);
        StringBuilder sb = new StringBuilder(len);
        sb.append((char) ('1' + rng.nextInt(9)));
        for (int i = 1; i < len; i++) {
            sb.append((char) ('0' + rng.nextInt(10)));
        }
        return sb.toString();
    }

    public static String maskedLast4(Random rng) {
        return String.format("%04d", rng.nextInt(10_000));
    }

    public static String otp(Random rng) {
        return String.format("%06d", 100_000 + rng.nextInt(900_000));
    }

    public static String obfuscate(String text, Random rng) {
        int mode = rng.nextInt(5);
        return switch (mode) {
            case 0 -> injectZeroWidth(text, rng);
            case 1 -> swapHomoglyphs(text, rng);
            case 2 -> leetspeak(text);
            case 3 -> spaceOutKeyWord(text);
            default -> injectFillers(text);
        };
    }

    private static String injectZeroWidth(String text, Random rng) {
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            out.append(text.charAt(i));
            if (i > 0 && Character.isLetter(text.charAt(i)) && rng.nextInt(5) == 0) {
                out.append('\u200B');
            }
        }
        return out.toString();
    }

    private static String swapHomoglyphs(String text, Random rng) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (rng.nextInt(3) == 0) {
                out.append(switch (c) {
                    case 'a' -> 'а';
                    case 'e' -> 'е';
                    case 'o' -> 'о';
                    case 'p' -> 'р';
                    case 'c' -> 'с';
                    case 'x' -> 'х';
                    default -> c;
                });
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String leetspeak(String text) {
        String[] words = text.split(" ");
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.length() >= 5 && w.chars().allMatch(Character::isLetter)) {
                words[i] = w
                        .replace('a', '4')
                        .replace('e', '3')
                        .replace('i', '1')
                        .replace('o', '0');
            }
        }
        return String.join(" ", words);
    }

    private static String spaceOutKeyWord(String text) {
        String[] targets = {"guaranteed", "risk free", "arrested", "otp", "pin", "cvv", "police"};
        String out = text;
        for (String t : targets) {
            int idx = out.toLowerCase().indexOf(t);
            if (idx >= 0) {
                String seg = out.substring(idx, idx + t.length());
                String spaced = seg.replaceAll("(?!^)", " ").trim();
                return out.substring(0, idx) + spaced + out.substring(idx + t.length());
            }
        }
        return out;
    }

    private static String injectFillers(String text) {
        String[] words = text.split(" ");
        if (words.length < 4) {
            return text;
        }
        int mid = words.length / 2;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i == mid) {
                sb.append("uh ").append(words[i]).append(" ");
            } else {
                sb.append(words[i]).append(" ");
            }
        }
        return sb.toString().trim();
    }
}
