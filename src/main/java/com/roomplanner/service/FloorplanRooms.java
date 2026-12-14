package com.roomplanner.service;

import com.roomplanner.service.FloorplanImageImporter.Line;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 벽 중심선으로 둘러싸인 닫힌 공간을 방 꼭짓점(벽 중심선이 만나는 점)으로 찾아 주는 도우미.
 *
 * <p>방법: 모든 벽의 중심선 좌표(와 벽 끝 좌표)로 격자를 만들고, 격자 칸을 '벽으로 막힌 경계'를 넘지 못하게
 * 이어 붙인다. 바깥에서 닿는 칸 묶음은 건물 밖, 나머지 묶음이 방이다. 방의 윤곽은 칸들의 합집합 둘레이고,
 * 둘레가 벽 중심선 위에 있으므로 방 꼭짓점이 벽 중심선 교차점에 정확히 놓인다.
 */
final class FloorplanRooms {

    private FloorplanRooms() {}

    /**
     * @param walls        벽 목록(픽셀 좌표)
     * @param minAreaPx2   이보다 작은 공간은 방이 아님 (px²)
     * @return 방 하나당 꼭짓점 [x, y] 배열 (픽셀 좌표), 위→아래·왼→오른 순서
     */
    static List<double[][]> detect(List<Line> walls, double minAreaPx2) {
        if (walls.size() < 3) return List.of();

        List<Double> xv = new ArrayList<>();
        List<Double> yv = new ArrayList<>();
        for (Line l : walls) {
            if (l.horizontal) {
                yv.add(l.axis);
                xv.add(l.a);
                xv.add(l.b);
            } else {
                xv.add(l.axis);
                yv.add(l.a);
                yv.add(l.b);
            }
        }
        double[] xs = cluster(xv, 2.5);
        double[] ys = cluster(yv, 2.5);
        int nx = xs.length, ny = ys.length;
        if (nx < 2 || ny < 2 || (long) nx * ny > 40000) return List.of();

        Grid g = new Grid(walls, xs, ys);
        int[][] label = g.flood();

        // 방 하나씩 윤곽 만들기
        List<double[][]> rooms = new ArrayList<>();
        int roomCount = g.roomCount;
        for (int id = 1; id <= roomCount; id++) {
            double area = 0;
            for (int i = 1; i < nx; i++) {
                for (int j = 1; j < ny; j++) {
                    if (label[i][j] == id) area += (xs[i] - xs[i - 1]) * (ys[j] - ys[j - 1]);
                }
            }
            if (area < minAreaPx2) continue;
            double[][] poly = outline(label, id, xs, ys);
            if (poly != null && poly.length >= 3) rooms.add(poly);
        }
        rooms.sort(Comparator.<double[][]>comparingDouble(p -> Math.round(centroidY(p) / 100.0))
                .thenComparingDouble(FloorplanRooms::centroidX));
        return rooms;
    }

    private static double centroidX(double[][] p) {
        double s = 0;
        for (double[] v : p) s += v[0];
        return s / p.length;
    }

    private static double centroidY(double[][] p) {
        double s = 0;
        for (double[] v : p) s += v[1];
        return s / p.length;
    }

    /** 비슷한 값(tol 이내)끼리 묶고 묶음의 중앙값을 대표로 하여 정렬된 좌표 목록을 만든다. */
    private static double[] cluster(List<Double> values, double tol) {
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        List<Double> reps = new ArrayList<>();
        int start = 0;
        while (start < sorted.size()) {
            int end = start;
            while (end + 1 < sorted.size()
                    && sorted.get(end + 1) - sorted.get(end) <= tol
                    && sorted.get(end + 1) - sorted.get(start) <= 2 * tol) {
                end++;
            }
            reps.add(sorted.get((start + end) / 2));
            start = end + 1;
        }
        double[] out = new double[reps.size()];
        for (int i = 0; i < out.length; i++) out[i] = reps.get(i);
        return out;
    }

    // ----------------------------------------------------------------------
    // 격자 칸 이어 붙이기
    // ----------------------------------------------------------------------

    private static final class Grid {
        final List<Line> walls;
        final double[] xs, ys;
        final int nx, ny;
        boolean[][] open;
        int roomCount;

        Grid(List<Line> walls, double[] xs, double[] ys) {
            this.walls = walls;
            this.xs = xs;
            this.ys = ys;
            this.nx = xs.length;
            this.ny = ys.length;
        }

        boolean isRing(int i, int j) {
            return i == 0 || j == 0 || i == nx || j == ny;
        }

        /** 점이 벽 사각형(중심선 ± 두께/2 + 1px, 양끝은 두께/2 만큼 연장) 안에 있는가. */
        boolean covered(double x, double y) {
            for (Line l : walls) {
                double half = l.thick / 2 + 1.0;
                double ext = l.thick / 2;
                if (l.horizontal) {
                    if (x >= l.a - ext && x <= l.b + ext && Math.abs(y - l.axis) <= half) return true;
                } else {
                    if (y >= l.a - ext && y <= l.b + ext && Math.abs(x - l.axis) <= half) return true;
                }
            }
            return false;
        }

        /** 이웃한 두 칸 (i,j) 과 (i+di, j+dj) 사이 경계가 벽으로 막혀 있는가. */
        boolean blocked(int i, int j, int di, int dj) {
            if (di != 0) {
                if (j < 1 || j > ny - 1) return false;                // 바깥 줄끼리는 막힘 없음
                int m = Math.min(i, i + di);
                return covered(xs[m], 0.5 * (ys[j - 1] + ys[j]));
            }
            if (i < 1 || i > nx - 1) return false;
            int m = Math.min(j, j + dj);
            return covered(0.5 * (xs[i - 1] + xs[i]), ys[m]);
        }

        /** label: -1 = 건물 밖, 0 = 벽 칸, k>0 = k 번 방. */
        int[][] flood() {
            open = new boolean[nx + 1][ny + 1];
            for (int i = 0; i <= nx; i++) {
                for (int j = 0; j <= ny; j++) {
                    open[i][j] = isRing(i, j) || !covered(0.5 * (xs[i - 1] + xs[i]), 0.5 * (ys[j - 1] + ys[j]));
                }
            }
            int[][] label = new int[nx + 1][ny + 1];
            ArrayDeque<int[]> queue = new ArrayDeque<>();
            for (int i = 0; i <= nx; i++) {
                for (int j = 0; j <= ny; j++) {
                    if (isRing(i, j)) {
                        label[i][j] = -1;
                        queue.add(new int[]{i, j});
                    }
                }
            }
            spread(queue, label, -1);

            roomCount = 0;
            for (int i = 1; i < nx; i++) {
                for (int j = 1; j < ny; j++) {
                    if (open[i][j] && label[i][j] == 0) {
                        roomCount++;
                        label[i][j] = roomCount;
                        queue.add(new int[]{i, j});
                        spread(queue, label, roomCount);
                    }
                }
            }
            return label;
        }

        private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        private void spread(ArrayDeque<int[]> queue, int[][] label, int id) {
            while (!queue.isEmpty()) {
                int[] c = queue.poll();
                for (int[] d : DIRS) {
                    int ni = c[0] + d[0], nj = c[1] + d[1];
                    if (ni < 0 || nj < 0 || ni > nx || nj > ny) continue;
                    if (!open[ni][nj] || label[ni][nj] != 0) continue;
                    if (blocked(c[0], c[1], d[0], d[1])) continue;
                    label[ni][nj] = id;
                    queue.add(new int[]{ni, nj});
                }
            }
        }
    }

    // ----------------------------------------------------------------------
    // 칸 묶음의 윤곽 (바깥 둘레)
    // ----------------------------------------------------------------------

    /** 시계 방향(화면 기준) 단위 변들을 이어 가장 넓은 고리를 꼭짓점 목록으로 돌려준다. */
    private static double[][] outline(int[][] label, int id, double[] xs, double[] ys) {
        int nx = xs.length, ny = ys.length;
        Map<Integer, List<Integer>> next = new HashMap<>();
        for (int i = 1; i < nx; i++) {
            for (int j = 1; j < ny; j++) {
                if (label[i][j] != id) continue;
                if (label[i][j - 1] != id) addEdge(next, vid(i - 1, j - 1, ny), vid(i, j - 1, ny));   // 위쪽 변: 왼→오른
                if (label[i + 1][j] != id) addEdge(next, vid(i, j - 1, ny), vid(i, j, ny));           // 오른쪽 변: 위→아래
                if (label[i][j + 1] != id) addEdge(next, vid(i, j, ny), vid(i - 1, j, ny));           // 아래쪽 변: 오른→왼
                if (label[i - 1][j] != id) addEdge(next, vid(i - 1, j, ny), vid(i - 1, j - 1, ny));   // 왼쪽 변: 아래→위
            }
        }
        Set<Long> used = new HashSet<>();
        double[][] best = null;
        double bestArea = 0;
        List<Integer> starts = new ArrayList<>(next.keySet());
        Collections.sort(starts);
        for (int start : starts) {
            for (int firstEnd : next.get(start)) {
                if (used.contains(edgeKey(start, firstEnd))) continue;
                List<Integer> loop = trace(next, used, start, firstEnd, ny);
                if (loop == null || loop.size() < 4) continue;
                double[][] poly = new double[loop.size()][2];
                for (int k = 0; k < loop.size(); k++) {
                    poly[k][0] = xs[loop.get(k) / ny];
                    poly[k][1] = ys[loop.get(k) % ny];
                }
                poly = dropCollinear(poly);
                double area = Math.abs(signedArea(poly));
                if (area > bestArea) {
                    bestArea = area;
                    best = poly;
                }
            }
        }
        return best;
    }

    private static int vid(int a, int b, int ny) {
        return a * ny + b;
    }

    private static void addEdge(Map<Integer, List<Integer>> next, int from, int to) {
        next.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
    }

    private static long edgeKey(int from, int to) {
        return ((long) from << 32) | (to & 0xFFFFFFFFL);
    }

    /** start→firstEnd 로 출발해 다시 start 로 돌아올 때까지 변을 따라간다. 갈림길에서는 오른쪽으로 꺾는 변을 우선. */
    private static List<Integer> trace(Map<Integer, List<Integer>> next, Set<Long> used,
                                       int start, int firstEnd, int ny) {
        List<Integer> loop = new ArrayList<>();
        loop.add(start);
        used.add(edgeKey(start, firstEnd));
        int prev = start, cur = firstEnd;
        int guard = 0;
        while (cur != start) {
            if (++guard > 100000) return null;
            loop.add(cur);
            List<Integer> outs = next.get(cur);
            if (outs == null) return null;
            int dx = dirX(prev, cur, ny), dy = dirY(prev, cur, ny);
            int pick = -1, pickRank = 99;
            for (int cand : outs) {
                if (used.contains(edgeKey(cur, cand))) continue;
                int cx = dirX(cur, cand, ny), cy = dirY(cur, cand, ny);
                int rank;
                if (cx == -dy && cy == dx) rank = 0;          // 오른쪽 꺾기 (화면 기준 시계 방향)
                else if (cx == dx && cy == dy) rank = 1;      // 직진
                else rank = 2;                                // 왼쪽 꺾기
                if (rank < pickRank) {
                    pickRank = rank;
                    pick = cand;
                }
            }
            if (pick < 0) return null;
            used.add(edgeKey(cur, pick));
            prev = cur;
            cur = pick;
        }
        return loop;
    }

    private static int dirX(int from, int to, int ny) {
        return Integer.signum(to / ny - from / ny);
    }

    private static int dirY(int from, int to, int ny) {
        return Integer.signum(to % ny - from % ny);
    }

    private static double[][] dropCollinear(double[][] poly) {
        List<double[]> out = new ArrayList<>();
        int n = poly.length;
        for (int i = 0; i < n; i++) {
            double[] a = poly[(i + n - 1) % n], b = poly[i], c = poly[(i + 1) % n];
            double cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0]);
            if (Math.abs(cross) > 1e-9) out.add(b);
        }
        return out.toArray(new double[0][]);
    }

    private static double signedArea(double[][] p) {
        double s = 0;
        for (int i = 0; i < p.length; i++) {
            double[] a = p[i], b = p[(i + 1) % p.length];
            s += a[0] * b[1] - b[0] * a[1];
        }
        return s / 2;
    }
}
