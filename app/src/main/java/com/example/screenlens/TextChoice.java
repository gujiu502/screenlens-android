package com.example.screenlens;

public final class TextChoice {
    private TextChoice() {}

    static String best(String first, String second) {
        String a = first == null ? "" : first.trim();
        String b = second == null ? "" : second.trim();
        return score(b) > score(a) ? b : a;
    }

    private static int score(String text) {
        int score = 0;
        for (int i = 0; i < text.length(); i++) {
            int codePoint = text.codePointAt(i);
            if (Character.isLetterOrDigit(codePoint)) score++;
            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) score++;
            if (Character.charCount(codePoint) == 2) i++;
        }
        return score;
    }

    public static void main(String[] args) {
        assert "你好，世界".equals(best(" hi ", " 你好，世界 "));
        assert "clear text".equals(best(" clear text ", null));
    }
}
