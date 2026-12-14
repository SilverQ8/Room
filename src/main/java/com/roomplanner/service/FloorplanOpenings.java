package com.roomplanner.service;

import com.roomplanner.model.Opening;
import com.roomplanner.service.FloorplanImageImporter.Line;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 평면도 이미지의 '벽이 끊어진 자리'를 문/창문으로 바꾸는 도우미.
 *
 * <p>굵은 벽만 남긴 영상에서는 문·창문 자리가 빈 틈으로 보인다. 같은 직선 위에서 0.5~3.2m 떨어진 두 벽 조각은
 * 한 장의 벽으로 이어 붙이고(bridge), 틈 자리의 원본 그림을 살펴 문인지 창문인지 정한다(classify).
 * <ul>
 *   <li>창문: 틈을 가로지르는 얇은 평행선이 두 줄 이상 (벽 두께 범위 안)</li>
 *   <li>문: 경첩에서 틈 폭만한 반지름으로 그린 1/4 원호(와 문짝 선)가 있음 (양쪽 경첩·양쪽 방향·두 짝 문 모두 검사)</li>
 *   <li>둘 다 아니면: 1.5m 넘으면 창문, 아니면 문</li>
 * </ul>
 */
final class FloorplanOpenings {

    private FloorplanOpenings() {}

    // ----------------------------------------------------------------------
    // 끊어진 벽 이어 붙이기
    // ----------------------------------------------------------------------

    /**
     * 같은 직선 위의 벽 조각들 사이 틈(gapMin~gapMax px)을 이어 붙인 새 벽 목록을 돌려준다.
     * 이어 붙인 벽의 {@link Line#gaps} 에 틈 구간이 기록된다.
     */
    static List<Line> bridge(List<Line> in, double gapMinPx, double gapMaxPx) {
        List<Line> out = new ArrayList<>();
        for (boolean horizontal : new boolean[]{true, false}) {
            List<Line> group = new ArrayList<>();
            List<Line> across = new ArrayList<>();
            for (Line l : in) {
                if (l.horizontal == horizontal) group.add(l);
                else across.add(l);
            }
            group.sort(Comparator.comparingDouble(l -> l.a));

            int n = group.size();
            int[] next = new int[n];
            Arrays.fill(next, -1);
            boolean[] hasPrev = new boolean[n];
            for (int i = 0; i < n; i++) {
                Line p = group.get(i);
                int best = -1;
                double bestGap = Double.MAX_VALUE;
                for (int j = 0; j < n; j++) {
                    if (j == i || hasPrev[j]) continue;
                    Line q = group.get(j);
                    double gap = q.a - p.b;
                    if (gap < gapMinPx || gap > gapMaxPx || gap >= bestGap) continue;
                    double tol = Math.max(5.0, 0.6 * Math.max(p.thick, q.thick));
                    if (Math.abs(p.axis - q.axis) > tol) continue;                 // 같은 직선이어야
                    double hi = Math.max(p.thick, q.thick);
                    double lo = Math.max(1e-6, Math.min(p.thick, q.thick));
                    if (hi / lo > 1.7) continue;                                   // 두께가 비슷해야
                    if (crossed(across, p, q)) continue;                           // 틈 한가운데로 다른 벽이 지나가면 안 됨
                    best = j;
                    bestGap = gap;
                }
                if (best >= 0) {
                    next[i] = best;
                    hasPrev[best] = true;
                }
            }
            for (int i = 0; i < n; i++) {
                if (hasPrev[i]) continue;                                          // 사슬의 머리만 출발점
                List<Line> members = new ArrayList<>();
                for (int k = i; k >= 0; k = next[k]) members.add(group.get(k));
                out.add(members.size() == 1 ? members.get(0) : chain(members));
            }
        }
        resnap(out, 8.0);
        return out;
    }

    /** p 와 q 사이 틈의 안쪽(양끝 3px 제외)을 가로지르는 수직 방향 벽이 있는가. */
    private static boolean crossed(List<Line> across, Line p, Line q) {
        double axis = 0.5 * (p.axis + q.axis);
        for (Line v : across) {
            if (v.axis > p.b + 3 && v.axis < q.a - 3
                    && axis >= v.a - v.thick / 2 && axis <= v.b + v.thick / 2) {
                return true;
            }
        }
        return false;
    }

    /** 이어 붙인 한 장의 벽: 축 위치·두께는 조각 길이로 가중 평균, 틈 구간은 gaps 에 기록. */
    private static Line chain(List<Line> members) {
        double wSum = 0, axisSum = 0, thickSum = 0;
        for (Line m : members) {
            double w = Math.max(1.0, m.length());
            wSum += w;
            axisSum += m.axis * w;
            thickSum += m.thick * w;
        }
        Line first = members.get(0);
        Line last = members.get(members.size() - 1);
        Line c = new Line(first.horizontal, axisSum / wSum, first.a, last.b, thickSum / wSum);
        for (int k = 0; k + 1 < members.size(); k++) {
            c.gaps.add(new double[]{members.get(k).b, members.get(k + 1).a});
        }
        return c;
    }

    /** 이어 붙이며 축 위치가 조금 움직였으므로, 직각으로 만나는 벽의 끝을 새 중심선에 다시 맞춘다. */
    private static void resnap(List<Line> lines, double tol) {
        for (Line l : lines) {
            for (int end = 0; end < 2; end++) {
                double pos = (end == 0) ? l.a : l.b;
                double bestDist = tol + 1e-9;
                double target = pos;
                for (Line m : lines) {
                    if (m.horizontal == l.horizontal) continue;
                    boolean spans = l.axis >= m.a - tol && l.axis <= m.b + tol;
                    double d = Math.abs(pos - m.axis);
                    if (spans && d < bestDist) {
                        bestDist = d;
                        target = m.axis;
                    }
                }
                if (end == 0) l.a = target;
                else l.b = target;
            }
        }
    }

    // ----------------------------------------------------------------------
    // 원본 그림에서 선(잉크) 찾기
    // ----------------------------------------------------------------------

    /** 정규화된 원본 영상에서 '주변보다 확실히 어두운 얇은 선' 픽셀을 찾아 주는 도구. */
    static final class Ink {
        private static final int CONTRAST = 55;   // 주변 배경보다 이만큼 이상 어두우면 선
        private final int w, h;
        private final int[] lum;

        Ink(BufferedImage img) {
            this.w = img.getWidth();
            this.h = img.getHeight();
            this.lum = FloorplanImageImporter.luminance(img);
        }

        boolean at(int x, int y) {
            if (x < 0 || y < 0 || x >= w || y >= h) return false;
            int v = lum[y * w + x];
            if (v > 200) return false;
            int mx = 0;
            for (int yy = Math.max(0, y - 3); yy <= Math.min(h - 1, y + 3); yy++) {
                int row = yy * w;
                for (int xx = Math.max(0, x - 3); xx <= Math.min(w - 1, x + 3); xx++) {
                    if (lum[row + xx] > mx) mx = lum[row + xx];
                }
            }
            return v + CONTRAST <= mx;
        }

        /** 벽을 따라 u, 벽을 가로질러 v 인 좌표의 픽셀이 선인가. */
        boolean at(Line wall, int u, int v) {
            return wall.horizontal ? at(u, v) : at(v, u);
        }

        /** (u, v) 근처 3×3 안에 선이 있는가 (반올림 오차·선 번짐 허용). */
        boolean near(Line wall, double u, double v) {
            int cu = (int) Math.round(u), cv = (int) Math.round(v);
            for (int du = -1; du <= 1; du++) {
                for (int dv = -1; dv <= 1; dv++) {
                    if (at(wall, cu + du, cv + dv)) return true;
                }
            }
            return false;
        }
    }

    // ----------------------------------------------------------------------
    // 문 / 창문 구분
    // ----------------------------------------------------------------------

    static Opening.Type classify(Ink ink, Line wall, double g0, double g1, double mmPerPx) {
        if (looksLikeWindow(ink, wall, g0, g1)) return Opening.Type.WINDOW;
        if (looksLikeDoor(ink, wall, g0, g1)) return Opening.Type.DOOR;
        return (g1 - g0) * mmPerPx > 1500 ? Opening.Type.WINDOW : Opening.Type.DOOR;
    }

    /** 벽 두께 범위 안에서 틈을 거의 끝까지 가로지르는 선(줄)이 두 개 이상이면 창문. */
    static boolean looksLikeWindow(Ink ink, Line wall, double g0, double g1) {
        int u0 = (int) Math.ceil(g0) + 3;
        int u1 = (int) Math.floor(g1) - 3;
        if (u1 - u0 < 6) return false;
        int vMin = (int) Math.floor(wall.axis - wall.thick / 2) - 1;
        int vMax = (int) Math.ceil(wall.axis + wall.thick / 2) + 1;
        int rows = vMax - vMin + 1;
        int cols = u1 - u0 + 1;

        boolean[] isLine = new boolean[rows];
        long totalInk = 0;
        for (int v = vMin; v <= vMax; v++) {
            int cnt = 0;
            for (int u = u0; u <= u1; u++) {
                if (ink.at(wall, u, v)) cnt++;
            }
            totalInk += cnt;
            isLine[v - vMin] = cnt >= 0.6 * cols;
        }
        int groups = 0;
        boolean inGroup = false;
        for (boolean b : isLine) {
            if (b && !inGroup) groups++;
            inGroup = b;
        }
        double bandFraction = totalInk / (double) ((long) rows * cols);
        return groups >= 2 || (groups >= 1 && bandFraction >= 0.12);
    }

    /** 경첩에서 틈 폭만한 반지름의 1/4 원호가 그려져 있으면 문 (두 짝 문은 폭의 절반 반지름도 검사). */
    static boolean looksLikeDoor(Ink ink, Line wall, double g0, double g1) {
        double gap = g1 - g0;
        double ht = wall.thick / 2;
        for (double scale : new double[]{0.88, 0.94, 1.0, 1.06}) {
            for (double radius : new double[]{gap * scale, gap * scale / 2}) {
                if (radius < ht + 6) continue;
                for (int hingeSide = 0; hingeSide < 2; hingeSide++) {
                    double hinge = (hingeSide == 0) ? g0 : g1;
                    double dir = (hingeSide == 0) ? 1 : -1;
                    for (int swing = -1; swing <= 1; swing += 2) {
                        double arc = arcCoverage(ink, wall, hinge, dir, swing, radius, ht);
                        if (arc < 0.45) continue;
                        double leaf = leafCoverage(ink, wall, hinge, swing, radius, ht);
                        if (arc >= 0.6 || leaf >= 0.6) return true;
                    }
                }
            }
        }
        return false;
    }

    private static double arcCoverage(Ink ink, Line wall, double hinge, double dir, int swing,
                                      double radius, double ht) {
        double phiMin = Math.asin(Math.min(0.9, (ht + 2) / radius));   // 벽 두께 안쪽은 제외
        double phiMax = Math.toRadians(86);
        if (phiMax <= phiMin) return 0;
        int samples = 14, hits = 0;
        for (int s = 0; s < samples; s++) {
            double phi = phiMin + (phiMax - phiMin) * s / (samples - 1.0);
            double u = hinge + dir * radius * Math.cos(phi);
            double v = wall.axis + swing * radius * Math.sin(phi);
            if (ink.near(wall, u, v)) hits++;
        }
        return hits / (double) samples;
    }

    private static double leafCoverage(Ink ink, Line wall, double hinge, int swing, double radius, double ht) {
        int samples = 12, hits = 0;
        for (int s = 0; s < samples; s++) {
            double t = 0.2 + 0.8 * s / (samples - 1.0);
            double v = wall.axis + swing * (ht + 2 + t * (radius - ht - 2));
            if (ink.near(wall, hinge, v)) hits++;
        }
        return hits / (double) samples;
    }
}
