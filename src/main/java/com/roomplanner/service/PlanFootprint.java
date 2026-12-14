package com.roomplanner.service;

import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.List;

/**
 * 그려 둔 도면의 "건물 외곽 면적"을 구한다. 건축물대장의 건축면적(외벽 중심선으로 둘러싼 수평투영면적)과
 * 같은 기준으로 비교하려고, 벽 안쪽 면이 아니라 벽 중심선 기준으로 잰다.
 *
 * <ol>
 *   <li>방(Room)이 있으면 방들의 합집합 면적 (서로 겹치거나 붙어 있어도 한 번만 센다).</li>
 *   <li>방이 없거나(이미지 인식으로 만든 벽만 있는 도면), 벽이 방보다 5% 넘게 더 넓은 영역을 둘러싸고 있으면
 *       벽으로 둘러싸인 영역을 격자로 채워서 잰다.</li>
 * </ol>
 */
public final class PlanFootprint {
    private PlanFootprint() {}

    public enum Source {
        ROOMS("방들의 합집합"), WALLS("벽으로 둘러싸인 영역"), NONE("계산할 수 없음");

        public final String label;

        Source(String label) { this.label = label; }
    }

    public record Result(double areaMm2, Source source, int roomCount) {
        public double areaM2() { return areaMm2 / 1_000_000.0; }

        public boolean isValid() { return source != Source.NONE && areaMm2 > 0; }
    }

    /** 벽 기준 값이 방 합집합보다 이 비율을 넘게 클 때만 벽 기준을 쓴다 (격자 오차 ±1%에 결과가 흔들리지 않게). */
    static final double WALLS_PREFERRED_RATIO = 1.05;

    public static Result measure(Plan plan) {
        double rooms = roomsUnionAreaMm2(plan.getRooms());
        double walls = wallsEnclosedAreaMm2(plan.getWalls());
        if (rooms > 0 && walls <= rooms * WALLS_PREFERRED_RATIO) {
            return new Result(rooms, Source.ROOMS, plan.getRooms().size());
        }
        if (walls > 0) {
            return new Result(walls, Source.WALLS, plan.getRooms().size());
        }
        return new Result(0, Source.NONE, plan.getRooms().size());
    }

    /** 도면 전체 크기를 바꿀 때 기준이 되는 점: 벽 끝점과 방 꼭짓점을 모두 감싸는 상자의 가운데. 비었으면 (0,0). */
    public static Point2D centerOf(Plan plan) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        boolean any = false;
        for (Wall w : plan.getWalls()) {
            for (Point2D p : new Point2D[]{w.start(), w.end()}) {
                minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
                minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
                any = true;
            }
        }
        for (Room r : plan.getRooms()) {
            for (Point2D p : r.getCorners()) {
                minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
                minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
                any = true;
            }
        }
        return any ? new Point2D((minX + maxX) / 2, (minY + maxY) / 2) : new Point2D(0, 0);
    }

    // ------------------------------------------------------------------
    // 방들의 합집합
    // ------------------------------------------------------------------

    static double roomsUnionAreaMm2(List<Room> rooms) {
        Area union = new Area();
        for (Room r : rooms) {
            List<Point2D> cs = r.getCorners();
            if (cs.size() < 3) continue;
            Path2D.Double p = new Path2D.Double();
            p.moveTo(cs.get(0).x(), cs.get(0).y());
            for (int i = 1; i < cs.size(); i++) p.lineTo(cs.get(i).x(), cs.get(i).y());
            p.closePath();
            union.add(new Area(p));
        }
        // java.awt.geom.Area는 바깥 경계와 구멍(중정)을 서로 반대 방향으로 내보내므로 부호 있는 넓이의 합이 곧 실제 넓이다.
        return Math.abs(signedArea(union));
    }

    private static double signedArea(Area area) {
        PathIterator it = area.getPathIterator(null, 0.5);
        double[] c = new double[6];
        double sum = 0, cx = 0, cy = 0, startX = 0, startY = 0;
        while (!it.isDone()) {
            switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO -> { startX = cx = c[0]; startY = cy = c[1]; }
                case PathIterator.SEG_LINETO -> { sum += cx * c[1] - c[0] * cy; cx = c[0]; cy = c[1]; }
                case PathIterator.SEG_CLOSE -> { sum += cx * startY - startX * cy; cx = startX; cy = startY; }
                default -> { }
            }
            it.next();
        }
        return sum / 2;
    }

    // ------------------------------------------------------------------
    // 벽으로 둘러싸인 영역 (격자 채우기)
    // ------------------------------------------------------------------

    /**
     * 벽을 실제 두께로 격자에 그리고, 바깥에서부터 채워 들어가 닿지 않는 칸을 모두 "건물"로 본다.
     * 그 영역은 벽 바깥 면까지 포함하므로, 벽 두께의 절반만큼 깎아(침식) 벽 중심선 기준 넓이로 맞춘다.
     * 이 침식 덕분에 건물 밖으로 삐져나온 벽이나 떨어져 있는 벽은 자연히 빠진다.
     * 벽이 닫힌 영역을 이루지 못하면 0을 돌려준다.
     */
    static double wallsEnclosedAreaMm2(List<Wall> walls) {
        if (walls.size() < 3) return 0;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        double maxT = 0, sumT = 0, sumL = 0;
        for (Wall w : walls) {
            for (Point2D p : new Point2D[]{w.start(), w.end()}) {
                minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
                minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
            }
            maxT = Math.max(maxT, w.thickness());
            sumT += w.thickness() * w.length();
            sumL += w.length();
        }
        double maxDim = Math.max(maxX - minX, maxY - minY);
        if (sumL <= 0 || maxDim < 1000) return 0;

        double cell = Math.max(20, maxDim / 1800.0);          // 한 칸의 크기(mm), 격자는 최대 약 1800칸
        double margin = maxT + 4 * cell;
        int w = (int) Math.ceil((maxX - minX + 2 * margin) / cell) + 1;
        int h = (int) Math.ceil((maxY - minY + 2 * margin) / cell) + 1;

        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        for (Wall wl : walls) {
            float widthPx = (float) Math.max(2.0, wl.thickness() / cell);
            g.setStroke(new BasicStroke(widthPx, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));   // 모서리 틈을 덮는다
            g.draw(new Line2D.Double((wl.start().x() - minX + margin) / cell, (wl.start().y() - minY + margin) / cell,
                                     (wl.end().x() - minX + margin) / cell, (wl.end().y() - minY + margin) / cell));
        }
        g.dispose();

        byte[] pixels = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
        boolean[] wall = new boolean[w * h];
        for (int i = 0; i < wall.length; i++) wall[i] = pixels[i] != 0;

        // 가장자리(여백)에서 시작해 벽에 막힐 때까지 번지는 칸 = 바깥
        boolean[] outside = new boolean[w * h];
        int[] stack = new int[w * h];
        int sp = 0;
        stack[sp++] = 0;
        outside[0] = true;
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % w, y = i / w;
            if (x > 0)     sp = push(i - 1, wall, outside, stack, sp);
            if (x < w - 1) sp = push(i + 1, wall, outside, stack, sp);
            if (y > 0)     sp = push(i - w, wall, outside, stack, sp);
            if (y < h - 1) sp = push(i + w, wall, outside, stack, sp);
        }

        boolean[] building = new boolean[w * h];
        for (int i = 0; i < building.length; i++) building[i] = !outside[i];

        double avgThickness = sumT / sumL;
        int r = (int) Math.round(Math.max(2.0, avgThickness / cell) / 2.0);
        boolean[] core = erode(erode(building, w, h, r, true), w, h, r, false);

        long cells = 0;
        for (boolean b : core) if (b) cells++;
        return cells * cell * cell;
    }

    private static int push(int n, boolean[] wall, boolean[] outside, int[] stack, int sp) {
        if (!wall[n] && !outside[n]) {
            outside[n] = true;
            stack[sp++] = n;
        }
        return sp;
    }

    /** 반지름 r의 정사각형으로 한 방향씩 침식한다 (누적합으로 O(칸 수)). 격자 밖은 빈 칸으로 본다. */
    private static boolean[] erode(boolean[] src, int w, int h, int r, boolean horizontal) {
        boolean[] dst = new boolean[w * h];
        int len = horizontal ? w : h;
        int lines = horizontal ? h : w;
        int[] pre = new int[len + 1];
        for (int line = 0; line < lines; line++) {
            for (int k = 0; k < len; k++) {
                int idx = horizontal ? line * w + k : k * w + line;
                pre[k + 1] = pre[k] + (src[idx] ? 1 : 0);
            }
            for (int k = 0; k < len; k++) {
                int lo = k - r, hi = k + r;
                boolean full = lo >= 0 && hi < len && pre[hi + 1] - pre[lo] == 2 * r + 1;
                int idx = horizontal ? line * w + k : k * w + line;
                dst[idx] = full;
            }
        }
        return dst;
    }
}
