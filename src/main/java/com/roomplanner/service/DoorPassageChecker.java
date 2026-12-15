package com.roomplanner.service;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;

import java.util.ArrayList;
import java.util.List;

/**
 * 가구(3D 직육면체: W×D×H)가 도면의 문(2D 개구부: 문 폭×문 높이)을 통과할 수 있는지
 * 수학적으로 정확히 판정하는 서비스.
 */
public class DoorPassageChecker {

    /** 이 값(50mm = 5.0cm) 미만으로 폭 여유가 남으면 통과는 가능하지만 '여유 좁음(주의)'으로 판정한다. */
    public static final double NARROW_MARGIN_MM = 50.0;

    public enum Status {
        PASS("통과 가능"),
        WARN("여유 좁음"),
        FAIL("통과 불가");

        public final String label;
        Status(String label) { this.label = label; }
    }

    public record PoseResult(
            String poseName,
            boolean pass,
            double sectionWidthMm,
            double sectionHeightMm,
            double marginWidthMm,
            double marginHeightMm,
            String note
    ) {}

    public record CheckResult(
            Furniture furniture,
            Opening door,
            Status status,
            String summary,
            String recommendation,
            List<PoseResult> poses
    ) {}

    public CheckResult check(Furniture furniture, Opening door) {
        double w = furniture.getWidth();
        double d = furniture.getDepth();
        double h = furniture.getHeight();

        double dw = door.width();
        double dh = door.height();

        List<PoseResult> poses = new ArrayList<>();

        // 1. 기본 자세 (서서 반입): 바닥면(W×D) 유지, 높이 H
        // 문 폭 방향으로는 W 또는 D 중 좁은 쪽을 맞추고, 높이는 H가 문 높이를 넘지 않아야 함
        double normalMinHoriz = Math.min(w, d);
        boolean normalPass = (normalMinHoriz <= dw) && (h <= dh);
        poses.add(new PoseResult(
                "기본 자세 (서서 그대로 반입)",
                normalPass,
                normalMinHoriz, h,
                dw - normalMinHoriz, dh - h,
                normalPass
                        ? String.format("여유 폭 %.1f cm, 높이 여유 %.1f cm", (dw - normalMinHoriz) / 10.0, (dh - h) / 10.0)
                        : buildFailReason(normalMinHoriz, h, dw, dh)
        ));

        // 2. 옆으로 눕혀서 반입: 가구의 높이(H)를 문 폭으로, 바닥의 짧은 변을 높이로 (긴 변은 진행 방향)
        // 또는 바닥의 긴 변을 높이로 세울 수도 있으므로 둘 중 유리한 쪽 판단
        double minBase = Math.min(w, d);
        double maxBase = Math.max(w, d);

        boolean lieFlatPass = (h <= dw && minBase <= dh);
        boolean standLongPass = (h <= dw && maxBase <= dh);
        // 눕혔을 때 문에 걸리지 않는 최선의 단면 선택
        double lieSecW = h;
        double lieSecH = lieFlatPass ? minBase : maxBase;
        boolean liePass = lieFlatPass; // 가장 긴 변(maxBase)을 앞뒤 진행 방향으로 넣는 게 일반적

        // 만약 H를 높이로 두고 minBase를 폭으로 쓰는 건 1번(기본 자세)과 같음.
        // 만약 W 또는 D 중 하나를 진행 방향으로 하고, 나머지 하나를 높이로, H를 폭으로 두는 경우:
        poses.add(new PoseResult(
                "옆으로 눕혀서 반입 (두께 방향을 가로로)",
                liePass,
                lieSecW, lieSecH,
                dw - lieSecW, dh - lieSecH,
                liePass
                        ? String.format("여유 폭 %.1f cm, 높이 여유 %.1f cm", (dw - lieSecW) / 10.0, (dh - lieSecH) / 10.0)
                        : buildFailReason(lieSecW, lieSecH, dw, dh)
        ));

        // 3. 세워서 반입 (가장 긴 변을 수직 높이로 세우고, 나머지 두 변을 문 폭에 맞추는 경우)
        double[] sorted = {w, d, h};
        java.util.Arrays.sort(sorted);
        // 가장 작은 두 변: sorted[0], sorted[1], 가장 큰 변: sorted[2]
        // 세워서 반입 시 단면 후보: (sorted[0] × sorted[2]) 또는 (sorted[1] × sorted[2])
        boolean standPassA = (sorted[0] <= dw && sorted[2] <= dh);
        boolean standPassB = (sorted[1] <= dw && sorted[2] <= dh);
        // 사실 가장 이상적인 직각 통과는 가장 긴 변(sorted[2])을 진행 방향으로 두고 (sorted[0] × sorted[1])을 단면으로 넣는 것!
        // 단, 앞뒤 공간이 충분하다면 sorted[0] <= dw && sorted[1] <= dh 일 때 무조건 통과 가능
        boolean bestOrthoPass = (sorted[0] <= dw && sorted[1] <= dh) || (sorted[1] <= dw && sorted[0] <= dh);
        double bestSecW = (sorted[0] <= dw && sorted[1] <= dh) ? sorted[0] : Math.min(sorted[0], sorted[1]);
        double bestSecH = (bestSecW == sorted[0]) ? sorted[1] : sorted[0];
        if (sorted[1] <= dw && sorted[0] <= dh && (dw - sorted[1]) >= 0) {
            // 높이가 더 낮은 쪽을 높이로 두거나 여유가 큰 쪽 선택
            if (dw - sorted[0] < dw - sorted[1]) {
                bestSecW = sorted[1];
                bestSecH = sorted[0];
            }
        }

        // 세워서 반입 (sorted[2]를 높이로 세워야 하는 특이 케이스도 체크)
        boolean verticalPass = standPassA || standPassB;
        double vertW = standPassB ? sorted[1] : sorted[0];
        double vertH = sorted[2];
        if (!bestOrthoPass && verticalPass) {
            poses.add(new PoseResult(
                    "세워서 반입 (긴 변을 수직으로)",
                    true,
                    vertW, vertH,
                    dw - vertW, dh - vertH,
                    String.format("여유 폭 %.1f cm, 높이 여유 %.1f cm", (dw - vertW) / 10.0, (dh - vertH) / 10.0)
            ));
        }

        // 4. 대각선 기울여 반입 (직각으로 안 들어가는 최소 단면 sorted[0] × sorted[1] 을 문 대각선으로 기울여 체크)
        Integer diagAngle = null;
        if (!normalPass && !liePass && !bestOrthoPass) {
            diagAngle = findDiagonalPassAngle(sorted[0], sorted[1], dw, dh);
            poses.add(new PoseResult(
                    "대각선으로 비스듬히 기울여 반입",
                    diagAngle != null,
                    sorted[0], sorted[1],
                    0, 0,
                    diagAngle != null
                            ? String.format("약 %d° 각도로 기울이면 대각선 통과 가능 (문틀 스침 주의)", diagAngle)
                            : String.format("대각선으로 기울여도 문(%.0f×%.0f cm)에 걸림", dw / 10.0, dh / 10.0)
            ));
        }

        // 최종 종합 판정 (통과 가능 / 여유 좁음 / 통과 불가 3단계)
        Status status;
        String summary;
        String recommendation;

        if (normalPass) {
            double marginW = dw - normalMinHoriz;
            boolean narrow = marginW < NARROW_MARGIN_MM;
            status = narrow ? Status.WARN : Status.PASS;
            summary = String.format("%s (폭 여유 %.1f cm)", narrow ? "여유 좁음" : "통과 가능", marginW / 10.0);
            recommendation = narrow
                    ? String.format("서서 통과할 수 있지만 좌우 여유가 %.1f cm로 좁아 문틀 긁힘에 주의가 필요합니다.", marginW / 10.0)
                    : "가구를 세우거나 눕히지 않고 반듯하게 들고 통과할 수 있습니다.";
        } else if (liePass) {
            double marginW = dw - lieSecW;
            boolean narrow = marginW < NARROW_MARGIN_MM;
            status = narrow ? Status.WARN : Status.PASS;
            summary = String.format("%s (옆으로 눕혀서 폭 여유 %.1f cm)", narrow ? "여유 좁음" : "통과 가능", marginW / 10.0);
            recommendation = narrow
                    ? String.format("옆으로 눕히면 통과하지만 폭 여유가 %.1f cm로 좁아 보양 후 운반하는 것이 좋습니다.", marginW / 10.0)
                    : String.format("옆으로 눕히면(%.0f cm) 문(%.0f cm)을 여유 있게 통과할 수 있습니다.", lieSecW / 10.0, dw / 10.0);
        } else if (bestOrthoPass) {
            double marginW = dw - bestSecW;
            boolean narrow = marginW < NARROW_MARGIN_MM;
            status = narrow ? Status.WARN : Status.PASS;
            summary = String.format("%s (방향 회전 시 폭 여유 %.1f cm)", narrow ? "여유 좁음" : "통과 가능", marginW / 10.0);
            recommendation = narrow
                    ? String.format("가구의 얇은 단면(%.0f×%.0f cm)을 맞추면 통과하나 여유 폭이 %.1f cm로 좁습니다.",
                            bestSecW / 10.0, bestSecH / 10.0, marginW / 10.0)
                    : String.format("가구의 얇은 단면(%.0f×%.0f cm)을 문 방향에 맞추면 통과 가능합니다.",
                            bestSecW / 10.0, bestSecH / 10.0);
        } else if (verticalPass) {
            double marginW = dw - vertW;
            boolean narrow = marginW < NARROW_MARGIN_MM;
            status = narrow ? Status.WARN : Status.PASS;
            summary = String.format("%s (세워서 폭 여유 %.1f cm)", narrow ? "여유 좁음" : "통과 가능", marginW / 10.0);
            recommendation = narrow
                    ? String.format("가구를 세워 통과할 수 있으나 좌우 여유가 %.1f cm로 좁습니다.", marginW / 10.0)
                    : "가구를 세워서 이동하면 문을 통과할 수 있습니다.";
        } else if (diagAngle != null) {
            status = Status.WARN;
            summary = String.format("여유 좁음 (대각선 %d° 기울여 통과)", diagAngle);
            recommendation = String.format("문틀 대각선 공간을 활용해 약 %d° 기울여 넣을 수 있으나 여유가 매우 좁습니다.", diagAngle);
        } else {
            status = Status.FAIL;
            summary = String.format("통과 불가 (최소 단면 %.0f×%.0f cm > 문 %.0f×%.0f cm)",
                    sorted[0] / 10.0, sorted[1] / 10.0, dw / 10.0, dh / 10.0);
            recommendation = "가구를 어떤 방향으로 돌려도 이 문으로 들어갈 수 없습니다. 분해 배송 또는 창문(사다리차) 반입이 필요합니다.";
        }

        return new CheckResult(furniture, door, status, summary, recommendation, poses);
    }

    // ------------------------------------------------------------------
    // 반입 경로 전체 검사: 바깥 → (현관문) → ... → 가구가 놓인 방
    // ------------------------------------------------------------------

    /** 경로 검사 결과: 지나야 하는 문들(바깥쪽부터)과 문마다의 판정. 경로가 없으면 doors가 비어 있다. */
    public record RouteResult(Furniture furniture, List<Opening> doors, List<CheckResult> perDoor,
                              Status status, String summary, String recommendation) {}

    /**
     * 바깥에서 가구가 놓인 방까지 지나야 하는 문을 전부 찾아 하나씩 검사한다.
     * 길이 여러 개면 가구가 모든 문을 통과하는 길을 우선 고르고, 없으면 문 수가 가장 적은 길을 고른다.
     * 문은 양쪽 옆(벽 법선 방향)에 어느 방이 있는지로 이어 붙이고, 어느 방도 아닌 쪽은 "바깥"으로 본다.
     */
    public RouteResult checkRoute(Plan plan, Furniture f) {
        List<Room> rooms = plan.getRooms();
        int outside = rooms.size();
        int target = -1;
        for (int i = 0; i < rooms.size(); i++) {
            if (rooms.get(i).contains(new Point2D(f.getX(), f.getY()))) { target = i; break; }
        }
        // 문마다 {한쪽 방, 다른 쪽 방}
        List<Opening> doors = new ArrayList<>();
        List<int[]> ends = new ArrayList<>();
        for (Opening o : plan.getOpenings()) {
            if (o.type() != Opening.Type.DOOR) continue;
            int[] sides = sidesOf(o, rooms, outside);
            if (sides[0] == sides[1]) continue;       // 같은 쪽끼리면 이동 경로가 아니다
            doors.add(o);
            ends.add(sides);
        }
        if (target < 0) {   // 방 밖에 있는 가구: 바깥과 맞닿은 문(현관) 중 가장 유리한 하나만 본다
            List<Opening> entrances = new ArrayList<>();
            for (int i = 0; i < doors.size(); i++) if (ends.get(i)[0] == outside || ends.get(i)[1] == outside) entrances.add(doors.get(i));
            return buildRoute(f, bestOf(f, entrances),
                    "가구가 방 안에 있지 않아 현관문만 검사했습니다.");
        }

        List<List<Opening>> routes = new ArrayList<>();
        dfs(outside, target, new boolean[rooms.size() + 1], new ArrayList<>(), doors, ends, routes);
        if (routes.isEmpty()) {
            return new RouteResult(f, List.of(), List.of(), Status.FAIL,
                    "반입 경로를 찾을 수 없음 (바깥에서 이 방까지 이어지는 문이 없음)",
                    "이 방으로 이어지는 문과 현관문(바깥과 맞닿은 문)이 배치되어 있는지 확인하세요.");
        }
        List<Opening> best = null;
        double bestScore = Double.MAX_VALUE;
        for (List<Opening> route : routes) {
            int fails = 0;
            int warns = 0;
            for (Opening o : route) {
                Status st = check(f, o).status();
                if (st == Status.FAIL) fails++;
                else if (st == Status.WARN) warns++;
            }
            double score = fails * 1000 + warns * 10 + route.size();
            if (score < bestScore) { bestScore = score; best = route; }
        }
        return buildRoute(f, best, null);
    }

    private List<Opening> bestOf(Furniture f, List<Opening> candidates) {
        for (Opening o : candidates) if (check(f, o).status() == Status.PASS) return List.of(o);
        for (Opening o : candidates) if (check(f, o).status() == Status.WARN) return List.of(o);
        return candidates.isEmpty() ? List.of() : List.of(candidates.get(0));
    }

    private RouteResult buildRoute(Furniture f, List<Opening> route, String note) {
        if (route.isEmpty()) {
            return new RouteResult(f, List.of(), List.of(), Status.FAIL,
                    "반입 경로를 찾을 수 없음 (바깥과 이어진 문이 없음)",
                    "벽에 현관문을 먼저 배치하세요.");
        }
        List<CheckResult> per = new ArrayList<>();
        int firstFail = -1;
        int firstWarn = -1;
        for (int i = 0; i < route.size(); i++) {
            CheckResult r = check(f, route.get(i));
            per.add(r);
            if (r.status() == Status.FAIL && firstFail < 0) firstFail = i;
            if (r.status() == Status.WARN && firstWarn < 0) firstWarn = i;
        }
        String tail = note == null ? "" : " " + note;
        if (firstFail >= 0) {
            return new RouteResult(f, route, per, Status.FAIL,
                    String.format("통과 불가 (경로 %d번째 문에서 막힘)", firstFail + 1),
                    per.get(firstFail).summary() + " — " + per.get(firstFail).recommendation() + tail);
        }
        if (firstWarn >= 0) {
            return new RouteResult(f, route, per, Status.WARN,
                    String.format("여유 좁음 (경로 %d번째 문 여유 %.0fcm 미만)", firstWarn + 1, NARROW_MARGIN_MM / 10.0),
                    per.get(firstWarn).summary() + " — " + per.get(firstWarn).recommendation() + tail);
        }
        return new RouteResult(f, route, per, Status.PASS,
                String.format("통과 가능 (경로의 문 %d개 모두 통과)", route.size()),
                "바깥에서 들여놓을 때 지나는 모든 문을 통과할 수 있습니다." + tail);
    }

    private void dfs(int at, int target, boolean[] seen, List<Opening> path,
                     List<Opening> doors, List<int[]> ends, List<List<Opening>> out) {
        if (at == target) { out.add(new ArrayList<>(path)); return; }
        seen[at] = true;
        for (int i = 0; i < doors.size(); i++) {
            int[] e = ends.get(i);
            int next = e[0] == at ? e[1] : e[1] == at ? e[0] : -1;
            if (next < 0 || seen[next]) continue;
            path.add(doors.get(i));
            dfs(next, target, seen, path, doors, ends, out);
            path.remove(path.size() - 1);
        }
        seen[at] = false;
    }

    /** 문 양쪽 바로 옆 점이 속한 방 번호(없으면 outside). */
    private int[] sidesOf(Opening o, List<Room> rooms, int outside) {
        Wall w = o.wall();
        Point2D c = w.pointAt(o.offset() + o.width() / 2.0);
        double len = Math.max(1, w.length());
        double ux = (w.end().x() - w.start().x()) / len, uy = (w.end().y() - w.start().y()) / len;
        double off = w.thickness() / 2.0 + 100;
        int a = roomAt(rooms, new Point2D(c.x() - uy * off, c.y() + ux * off), outside);
        int b = roomAt(rooms, new Point2D(c.x() + uy * off, c.y() - ux * off), outside);
        return new int[]{a, b};
    }

    private int roomAt(List<Room> rooms, Point2D p, int outside) {
        for (int i = 0; i < rooms.size(); i++) if (rooms.get(i).contains(p)) return i;
        return outside;
    }

    private String buildFailReason(double secW, double secH, double dw, double dh) {
        if (secW > dw && secH > dh) {
            return String.format("폭 %.1f cm 초과, 높이 %.1f cm 초과", (secW - dw) / 10.0, (secH - dh) / 10.0);
        } else if (secW > dw) {
            return String.format("문 폭(%.0f cm)보다 %.1f cm 넓음", dw / 10.0, (secW - dw) / 10.0);
        } else {
            return String.format("문 높이(%.0f cm)보다 %.1f cm 높음", dh / 10.0, (secH - dh) / 10.0);
        }
    }

    /**
     * 단면 (a × b) 직사각형을 각도 theta로 기울였을 때 문 단면 (dw × dh) 안에 들어가는 최소/최적 각도 탐색.
     */
    private Integer findDiagonalPassAngle(double a, double b, double dw, double dh) {
        for (int deg = 1; deg <= 89; deg++) {
            double rad = Math.toRadians(deg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double projW = a * cos + b * sin;
            double projH = a * sin + b * cos;
            // 1mm 여유를 두고 내접하는지 확인
            if (projW <= dw - 1.0 && projH <= dh - 1.0) {
                return deg;
            }
        }
        return null;
    }
}
