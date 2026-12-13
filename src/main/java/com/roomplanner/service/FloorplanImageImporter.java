package com.roomplanner.service;

import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Wall;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 평면도 이미지(JPG/PNG)에서 굵은 검은 벽체를 자동 인식하여 직교 벽 선분(Wall)으로 변환하는 서비스.
 * - 모폴로지 열기(Erosion -> Dilation)로 얇은 치수선, 글자, 가구 윤곽선을 제거한다.
 * - 수평/수직 스캔라인 밴드 병합으로 벽 중심선을 추출한다.
 * - 인접한 끝점을 T/L 교차점으로 스냅하여 도면 벽체가 깔끔하게 이어지도록 정리한다.
 */
public class FloorplanImageImporter {

    public record Params(
            int luminanceThreshold, // 0..255, 이 값보다 어두우면 벽 픽셀 후보 (기본 105)
            int erodeRadius,        // 1..5 px, 이 반경 이하의 얇은 선(치수선·가구·문자) 제거 (기본 2)
            int minWallLengthPx,    // 최소 벽 길이(px) (기본 28)
            int maxWallThickPx      // 최대 벽 두께(px), 너무 두꺼운 검정 블록 배제 (기본 42)
    ) {
        public static Params defaults() {
            return new Params(105, 2, 28, 42);
        }
    }

    /** 픽셀 좌표계로 추출된 벽 선분 (미리보기 및 mm 스케일 변환용). */
    public record PixelSegment(double x1, double y1, double x2, double y2, double thickPx, boolean horizontal) {
        public double lengthPx() {
            return Math.hypot(x2 - x1, y2 - y1);
        }
    }

    public record DetectionResult(
            BufferedImage normalizedImage,
            double scaleFromOriginal, // normalizedPx / originalPx
            List<PixelSegment> segments
    ) {}

    /** 이미지를 적절한 해상도(긴 변 최대 1200px)로 정규화한 뒤 벽 선분들을 추출한다. */
    public DetectionResult detectWalls(BufferedImage original, Params params) {
        int origW = original.getWidth();
        int origH = original.getHeight();
        int maxDim = Math.max(origW, origH);
        double ratio = (maxDim > 1200) ? (1200.0 / maxDim) : 1.0;

        int w = Math.max(1, (int) Math.round(origW * ratio));
        int h = Math.max(1, (int) Math.round(origH * ratio));

        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(original, 0, 0, w, h, null);
        g.dispose();

        // 1. 밝기 기준 이진화
        boolean[][] raw = new boolean[h][w];
        int thresh = params.luminanceThreshold();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int gr = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                double lum = 0.299 * r + 0.587 * gr + 0.114 * b;
                if (lum < thresh) {
                    raw[y][x] = true;
                }
            }
        }

        // 2. 모폴로지 열기(Erode -> Dilate): 얇은 선/문자/치수선 제거
        boolean[][] clean = raw;
        int rad = Math.max(0, Math.min(6, params.erodeRadius()));
        if (rad > 0) {
            boolean[][] eroded = erode(raw, w, h, rad);
            clean = dilate(eroded, w, h, rad);
        }

        // 3. 수평/수직 벽 밴드 추출
        List<PixelSegment> horiz = extractHorizontalWalls(clean, w, h, params.minWallLengthPx(), params.maxWallThickPx());
        List<PixelSegment> vert = extractVerticalWalls(clean, w, h, params.minWallLengthPx(), params.maxWallThickPx());

        List<PixelSegment> all = new ArrayList<>();
        all.addAll(mergeCollinear(horiz, true, 8.0, 12.0));
        all.addAll(mergeCollinear(vert, false, 8.0, 12.0));

        // 4. 교차점 및 끝점 직교 스냅
        List<PixelSegment> snapped = snapIntersections(all, 22.0);

        return new DetectionResult(img, ratio, snapped);
    }

    /** 픽셀 단위로 추출된 벽 선분들을 실제 mm 단위의 Plan(Wall 목록)으로 변환한다. */
    public Plan toPlan(DetectionResult det, double mmPerNormPx, double wallThicknessMm, double wallHeightMm) {
        Plan plan = new Plan();
        for (PixelSegment seg : det.segments()) {
            double x1 = Math.round(seg.x1() * mmPerNormPx / 10.0) * 10.0;
            double y1 = Math.round(seg.y1() * mmPerNormPx / 10.0) * 10.0;
            double x2 = Math.round(seg.x2() * mmPerNormPx / 10.0) * 10.0;
            double y2 = Math.round(seg.y2() * mmPerNormPx / 10.0) * 10.0;
            if (Math.hypot(x2 - x1, y2 - y1) >= 100.0) {
                plan.addWall(new Wall(new Point2D(x1, y1), new Point2D(x2, y2), wallThicknessMm, wallHeightMm));
            }
        }
        return plan;
    }

    // ----------------------------------------------------------------------
    // 모폴로지 연산 (침식 / 팽창)
    // ----------------------------------------------------------------------

    private static boolean[][] erode(boolean[][] src, int w, int h, int r) {
        boolean[][] dst = new boolean[h][w];
        for (int y = r; y < h - r; y++) {
            for (int x = r; x < w - r; x++) {
                if (!src[y][x]) continue;
                boolean ok = true;
                outer:
                for (int dy = -r; dy <= r; dy++) {
                    for (int dx = -r; dx <= r; dx++) {
                        if (!src[y + dy][x + dx]) {
                            ok = false;
                            break outer;
                        }
                    }
                }
                dst[y][x] = ok;
            }
        }
        return dst;
    }

    private static boolean[][] dilate(boolean[][] src, int w, int h, int r) {
        boolean[][] dst = new boolean[h][w];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!src[y][x]) continue;
                int y0 = Math.max(0, y - r), y1 = Math.min(h - 1, y + r);
                int x0 = Math.max(0, x - r), x1 = Math.min(w - 1, x + r);
                for (int yy = y0; yy <= y1; yy++) {
                    for (int xx = x0; xx <= x1; xx++) {
                        dst[yy][xx] = true;
                    }
                }
            }
        }
        return dst;
    }

    // ----------------------------------------------------------------------
    // 수평 / 수직 벽 밴드 추출
    // ----------------------------------------------------------------------

    private static class Band {
        double x1, x2;
        int yStart, yEnd;

        Band(double x1, double x2, int y) {
            this.x1 = x1;
            this.x2 = x2;
            this.yStart = y;
            this.yEnd = y;
        }

        double width() { return x2 - x1; }
        int thick() { return yEnd - yStart + 1; }
    }

    private static List<PixelSegment> extractHorizontalWalls(boolean[][] mask, int w, int h,
                                                             int minLenPx, int maxThickPx) {
        List<Band> active = new ArrayList<>();
        List<Band> finished = new ArrayList<>();

        for (int y = 0; y < h; y++) {
            List<double[]> runs = new ArrayList<>();
            int x = 0;
            while (x < w) {
                if (!mask[y][x]) { x++; continue; }
                int x0 = x;
                while (x < w && mask[y][x]) x++;
                int x1 = x - 1;
                if (x1 - x0 + 1 >= minLenPx) {
                    runs.add(new double[]{x0, x1});
                }
            }

            List<Band> nextActive = new ArrayList<>();
            boolean[] runUsed = new boolean[runs.size()];

            for (Band b : active) {
                int bestIdx = -1;
                double bestOverlap = 0;
                for (int i = 0; i < runs.size(); i++) {
                    if (runUsed[i]) continue;
                    double rx1 = runs.get(i)[0], rx2 = runs.get(i)[1];
                    double ov = Math.min(b.x2, rx2) - Math.max(b.x1, rx1);
                    if (ov >= Math.min(b.width(), rx2 - rx1) * 0.72
                            && Math.abs(b.x1 - rx1) <= 14 && Math.abs(b.x2 - rx2) <= 14) {
                        if (ov > bestOverlap) {
                            bestOverlap = ov;
                            bestIdx = i;
                        }
                    }
                }
                if (bestIdx >= 0) {
                    runUsed[bestIdx] = true;
                    double rx1 = runs.get(bestIdx)[0], rx2 = runs.get(bestIdx)[1];
                    b.x1 = Math.min(b.x1, rx1);
                    b.x2 = Math.max(b.x2, rx2);
                    b.yEnd = y;
                    nextActive.add(b);
                } else {
                    finished.add(b);
                }
            }

            for (int i = 0; i < runs.size(); i++) {
                if (!runUsed[i]) {
                    nextActive.add(new Band(runs.get(i)[0], runs.get(i)[1], y));
                }
            }
            active = nextActive;
        }
        finished.addAll(active);

        List<PixelSegment> out = new ArrayList<>();
        for (Band b : finished) {
            int th = b.thick();
            if (th >= 3 && th <= maxThickPx && b.width() >= minLenPx) {
                double cy = (b.yStart + b.yEnd) * 0.5;
                out.add(new PixelSegment(b.x1, cy, b.x2, cy, th, true));
            }
        }
        return out;
    }

    private static List<PixelSegment> extractVerticalWalls(boolean[][] mask, int w, int h,
                                                           int minLenPx, int maxThickPx) {
        List<Band> active = new ArrayList<>();
        List<Band> finished = new ArrayList<>();

        for (int x = 0; x < w; x++) {
            List<double[]> runs = new ArrayList<>();
            int y = 0;
            while (y < h) {
                if (!mask[y][x]) { y++; continue; }
                int y0 = y;
                while (y < h && mask[y][x]) y++;
                int y1 = y - 1;
                if (y1 - y0 + 1 >= minLenPx) {
                    runs.add(new double[]{y0, y1});
                }
            }

            List<Band> nextActive = new ArrayList<>();
            boolean[] runUsed = new boolean[runs.size()];

            for (Band b : active) {
                int bestIdx = -1;
                double bestOverlap = 0;
                for (int i = 0; i < runs.size(); i++) {
                    if (runUsed[i]) continue;
                    double ry1 = runs.get(i)[0], ry2 = runs.get(i)[1];
                    double ov = Math.min(b.x2, ry2) - Math.max(b.x1, ry1);
                    if (ov >= Math.min(b.width(), ry2 - ry1) * 0.72
                            && Math.abs(b.x1 - ry1) <= 14 && Math.abs(b.x2 - ry2) <= 14) {
                        if (ov > bestOverlap) {
                            bestOverlap = ov;
                            bestIdx = i;
                        }
                    }
                }
                if (bestIdx >= 0) {
                    runUsed[bestIdx] = true;
                    double ry1 = runs.get(bestIdx)[0], ry2 = runs.get(bestIdx)[1];
                    b.x1 = Math.min(b.x1, ry1);
                    b.x2 = Math.max(b.x2, ry2);
                    b.yEnd = x;
                    nextActive.add(b);
                } else {
                    finished.add(b);
                }
            }

            for (int i = 0; i < runs.size(); i++) {
                if (!runUsed[i]) {
                    nextActive.add(new Band(runs.get(i)[0], runs.get(i)[1], x));
                }
            }
            active = nextActive;
        }
        finished.addAll(active);

        List<PixelSegment> out = new ArrayList<>();
        for (Band b : finished) {
            int th = b.thick();
            if (th >= 3 && th <= maxThickPx && b.width() >= minLenPx) {
                double cx = (b.yStart + b.yEnd) * 0.5;
                out.add(new PixelSegment(cx, b.x1, cx, b.x2, th, false));
            }
        }
        return out;
    }

    // ----------------------------------------------------------------------
    // 동일선 병합 및 교차점 스냅
    // ----------------------------------------------------------------------

    private static List<PixelSegment> mergeCollinear(List<PixelSegment> segs, boolean horizontal,
                                                     double axisTol, double gapTol) {
        if (segs.isEmpty()) return segs;
        List<PixelSegment> sorted = new ArrayList<>(segs);
        sorted.sort(Comparator.comparingDouble(s -> horizontal ? s.y1() : s.x1()));

        List<PixelSegment> out = new ArrayList<>();
        boolean[] used = new boolean[sorted.size()];

        for (int i = 0; i < sorted.size(); i++) {
            if (used[i]) continue;
            PixelSegment cur = sorted.get(i);
            used[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = 0; j < sorted.size(); j++) {
                    if (used[j]) continue;
                    PixelSegment cand = sorted.get(j);
                    double axisDiff = horizontal ? Math.abs(cur.y1() - cand.y1()) : Math.abs(cur.x1() - cand.x1());
                    if (axisDiff > axisTol) continue;

                    double a0 = horizontal ? cur.x1() : cur.y1();
                    double a1 = horizontal ? cur.x2() : cur.y2();
                    double b0 = horizontal ? cand.x1() : cand.y1();
                    double b1 = horizontal ? cand.x2() : cand.y2();

                    if (b0 <= a1 + gapTol && a0 <= b1 + gapTol) {
                        double m0 = Math.min(a0, b0);
                        double m1 = Math.max(a1, b1);
                        double avgAxis = ((horizontal ? cur.y1() : cur.x1()) * cur.lengthPx()
                                + (horizontal ? cand.y1() : cand.x1()) * cand.lengthPx())
                                / Math.max(1.0, cur.lengthPx() + cand.lengthPx());
                        double avgThick = 0.5 * (cur.thickPx() + cand.thickPx());
                        cur = horizontal
                                ? new PixelSegment(m0, avgAxis, m1, avgAxis, avgThick, true)
                                : new PixelSegment(avgAxis, m0, avgAxis, m1, avgThick, false);
                        used[j] = true;
                        changed = true;
                    }
                }
            }
            out.add(cur);
        }
        return out;
    }

    private static List<PixelSegment> snapIntersections(List<PixelSegment> segs, double snapTol) {
        List<PixelSegment> hList = new ArrayList<>();
        List<PixelSegment> vList = new ArrayList<>();
        for (PixelSegment s : segs) {
            if (s.horizontal()) hList.add(s);
            else vList.add(s);
        }

        // 수평 벽 끝점 <-> 수직 벽 선분 스냅
        List<PixelSegment> snappedH = new ArrayList<>();
        for (PixelSegment h : hList) {
            double x1 = h.x1(), x2 = h.x2(), y = h.y1();
            for (PixelSegment v : vList) {
                if (y >= v.y1() - snapTol && y <= v.y2() + snapTol) {
                    if (Math.abs(x1 - v.x1()) <= snapTol) x1 = v.x1();
                    if (Math.abs(x2 - v.x1()) <= snapTol) x2 = v.x1();
                }
            }
            snappedH.add(new PixelSegment(Math.min(x1, x2), y, Math.max(x1, x2), y, h.thickPx(), true));
        }

        // 수직 벽 끝점 <-> 수평 벽 선분 스냅
        List<PixelSegment> snappedV = new ArrayList<>();
        for (PixelSegment v : vList) {
            double y1 = v.y1(), y2 = v.y2(), x = v.x1();
            for (PixelSegment h : snappedH) {
                if (x >= h.x1() - snapTol && x <= h.x2() + snapTol) {
                    if (Math.abs(y1 - h.y1()) <= snapTol) y1 = h.y1();
                    if (Math.abs(y2 - h.y1()) <= snapTol) y2 = h.y1();
                }
            }
            snappedV.add(new PixelSegment(x, Math.min(y1, y2), x, Math.max(y1, y2), v.thickPx(), false));
        }

        List<PixelSegment> out = new ArrayList<>(snappedH.size() + snappedV.size());
        out.addAll(snappedH);
        out.addAll(snappedV);
        return out;
    }
}
