package com.example.screenlens;

public final class CaptureSize {
    private CaptureSize() {}

    static int[] fitWithin(int width, int height, int maxEdge) {
        int largest = Math.max(width, height);
        if (largest <= maxEdge) return new int[]{width, height};
        float scale = maxEdge / (float) largest;
        return new int[]{Math.max(2, Math.round(width * scale)), Math.max(2, Math.round(height * scale))};
    }

    public static void main(String[] args) {
        int[] portrait = fitWithin(1440, 3200, 1440);
        assert portrait[0] == 648 && portrait[1] == 1440;
        int[] small = fitWithin(1280, 720, 1440);
        assert small[0] == 1280 && small[1] == 720;
    }
}
