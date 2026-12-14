package com.roomplanner.service;

/**
 * 그려 둔 도면의 외곽 면적을 실제(건축물대장 등) 면적에 맞추는 배율 계산.
 * 면적 비율 target/current 의 제곱근이 길이 배율이다 (가로·세로를 같은 비율로 키우므로 모양은 그대로).
 */
public final class AreaFit {
    private AreaFit() {}

    public enum Level {
        /** 평범한 보정 범위. */
        OK,
        /** 많이 다르다 — 도면이 일부만 그려졌거나 기준 면적을 잘못 골랐을 수 있다. */
        WARN,
        /** 터무니없이 다르다 — 적용 전에 반드시 확인받는다. */
        BAD,
        /** 계산할 수 없다 (현재 면적 또는 기준 면적이 없다). */
        INVALID
    }

    public record Preview(double currentM2, double targetM2, double lengthFactor, Level level, String message) {
        public boolean canApply() { return level != Level.INVALID; }
    }

    /** 길이 배율이 이 범위 안이면 정상으로 본다 (면적으로는 약 0.36배 ~ 2.9배). */
    static final double OK_MIN = 0.6, OK_MAX = 1.7;
    /** 이 범위 밖이면 사실상 다른 건물/다른 기준이다 (면적으로는 약 0.09배 ~ 11배). */
    static final double WARN_MIN = 0.3, WARN_MAX = 3.3;

    public static Preview preview(double currentAreaMm2, double targetAreaM2) {
        double currentM2 = currentAreaMm2 / 1_000_000.0;
        if (!(currentM2 > 0)) {
            return new Preview(0, targetAreaM2, 1, Level.INVALID,
                    "현재 도면의 외곽 면적을 계산할 수 없습니다. 벽으로 닫힌 도형이나 방을 먼저 그려 주세요.");
        }
        if (!(targetAreaM2 > 0) || Double.isInfinite(targetAreaM2)) {
            return new Preview(currentM2, 0, 1, Level.INVALID, "맞출 기준 면적을 정해 주세요.");
        }
        double k = Math.sqrt(targetAreaM2 / currentM2);
        Level level = (k >= OK_MIN && k <= OK_MAX) ? Level.OK
                : (k >= WARN_MIN && k <= WARN_MAX) ? Level.WARN : Level.BAD;
        String change = String.format("길이 %+.1f%% (×%.3f), 면적 %.2f㎡ → %.2f㎡", (k - 1) * 100, k, currentM2, targetAreaM2);
        String message = switch (level) {
            case OK -> change;
            case WARN -> change + "\n배율이 큽니다. 도면이 건물의 일부만 그려졌거나, 다른 기준 면적을 고른 것은 아닌지 확인하세요.";
            case BAD -> change + "\n배율이 비정상적으로 큽니다. 다른 건물이거나 면적 종류가 맞지 않을 가능성이 큽니다.";
            case INVALID -> "";
        };
        return new Preview(currentM2, targetAreaM2, k, level, message);
    }
}
