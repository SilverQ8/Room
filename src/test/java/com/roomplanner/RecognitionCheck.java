package com.roomplanner;

import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;
import com.roomplanner.service.FloorplanImageImporter;
import com.roomplanner.service.FloorplanImageImporter.DetectionResult;
import com.roomplanner.service.FloorplanImageImporter.Params;
import com.roomplanner.service.FloorplanImageImporter.PlanOptions;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 평면도 이미지 인식 검증 (화면 없이).
 * 합성 평면도(10 m × 7 m, 방 4 · 문 4 · 창문 5)를 여러 모양으로 그려서
 * 벽 · 벽 두께 · 문/창문 · 방 · 자동 임계값이 정답과 맞는지 확인한다.
 *
 * 사용법: java ... com.roomplanner.RecognitionCheck
 */
public class RecognitionCheck {
    private static int failures = 0;
    private static int checks = 0;
    private static final FloorplanImageImporter IMP = new FloorplanImageImporter();

    public static void main(String[] args) throws Exception {
        System.out.println("--- 자동 인식 (벽 · 두께 · 문/창문 · 방) ---");

        BufferedImage black = SyntheticPlanImage.render(10, SyntheticPlanImage.Style.black());
        BufferedImage colored = SyntheticPlanImage.render(10, new SyntheticPlanImage.Style(0x000000, true, true));
        BufferedImage gray = SyntheticPlanImage.render(10, new SyntheticPlanImage.Style(0x969696, false, true));
        BufferedImage darkGray = SyntheticPlanImage.render(10, new SyntheticPlanImage.Style(0x505050, true, true));
        BufferedImage small = SyntheticPlanImage.render(20, SyntheticPlanImage.Style.black());
        BufferedImage jpeg = SyntheticPlanImage.jpeg(black, 0.55f);
        BufferedImage smallJpeg = SyntheticPlanImage.jpeg(small, 0.6f);

        full("검정 벽 + 치수선·글자·가구 윤곽", black, 10, 30);
        full("방마다 색칠한 도면", colored, 10, 30);
        full("회색 벽 (밝기 150)", gray, 10, 30);
        full("진한 회색 벽 + 색칠", darkGray, 10, 30);
        full("저해상도 (벽 12px/6px)", small, 20, 45);
        full("JPEG 압축 노이즈", jpeg, 10, 30);
        full("저해상도 + JPEG", smallJpeg, 20, 45);

        // 자동 밝기 기준: 회색 벽(150)에서는 150보다 높게 잡혀야 하고, 옛 고정값(105)은 놓친다.
        DetectionResult autoGray = IMP.detectWalls(gray, Params.defaults());
        check("회색 벽: 자동 임계값이 벽 밝기(150)보다 높다 (" + autoGray.usedThreshold() + ")",
                autoGray.usedThreshold() > 150 && autoGray.usedThreshold() < 255);
        DetectionResult autoBlack = IMP.detectWalls(black, Params.defaults());
        check("검정 벽: 자동 임계값이 20~200 (" + autoBlack.usedThreshold() + ")",
                autoBlack.usedThreshold() >= 20 && autoBlack.usedThreshold() <= 200);
        Plan oldGray = IMP.toPlan(IMP.detectWalls(gray, new Params(105, 2, 28, 44)), 10, 150, 2400);
        check("옛 고정값(105)은 회색 벽을 못 찾는다 → 자동 설정이 필요한 이유 (벽 " + oldGray.getWalls().size() + "개, 재현율 "
                + pct(recall(oldGray)) + ")", recall(oldGray) < 0.5);

        // 얇은 벽 (벽 5px 미만): 자동 침식 반경이 1 로 내려가야 한다
        BufferedImage thin = SyntheticPlanImage.render(40, SyntheticPlanImage.Style.black());   // 외벽 6px, 내벽 3px
        DetectionResult thinDet = IMP.detectWalls(thin, Params.defaults());
        Plan thinPlan = IMP.toPlan(thinDet, 40, 150, 2400, PlanOptions.all());
        check("얇은 벽(내벽 3px): 자동 침식 반경 1 (" + thinDet.usedErodeRadius() + "), 재현율 " + pct(recall(thinPlan)),
                thinDet.usedErodeRadius() == 1 && recall(thinPlan) >= 0.9);

        // ---- 옵션/호환 ----
        DetectionResult det = IMP.detectWalls(black, Params.defaults());
        Plan wallsOnly = IMP.toPlan(det, 10, 150, 2400);
        check("4인자 toPlan = 벽만 (문 " + wallsOnly.getOpenings().size() + ", 방 " + wallsOnly.getRooms().size() + ")",
                wallsOnly.getOpenings().isEmpty() && wallsOnly.getRooms().isEmpty() && !wallsOnly.getWalls().isEmpty());
        check("벽만: 두께는 입력값 150 하나로 통일", wallsOnly.getWalls().stream().allMatch(w -> w.thickness() == 150));
        Plan noRooms = IMP.toPlan(det, 10, 150, 2400, new PlanOptions(true, true, false));
        check("방 끄기: 방 0개, 문/창문은 그대로 9개", noRooms.getRooms().isEmpty() && noRooms.getOpenings().size() == 9);
        Plan noOpenings = IMP.toPlan(det, 10, 150, 2400, new PlanOptions(true, false, true));
        check("문/창문 끄기: 개구부 0개, 방은 그대로 (" + noOpenings.getRooms().size() + "개) — 끊긴 벽은 통벽으로 이어 붙여 방을 닫는다",
                noOpenings.getOpenings().isEmpty() && noOpenings.getRooms().size() == 4 && recall(noOpenings) >= 0.96);
        Plan bare = IMP.toPlan(det, 10, 150, 2400, new PlanOptions(true, false, false));
        check("문/창문·방 모두 끄고 두께만 실측: 개구부 0, 방 0, 끊긴 벽은 그대로 (재현율 " + pct(recall(bare)) + ")",
                bare.getOpenings().isEmpty() && bare.getRooms().isEmpty() && recall(bare) < 0.95);
        Plan fixedThick = IMP.toPlan(det, 10, 180, 2400, new PlanOptions(false, true, true));
        check("두께 실측 끄기: 모든 벽 180", fixedThick.getWalls().stream().allMatch(w -> w.thickness() == 180));

        // 옛 수동 모드: 정답 중심선은 문·창 자리까지 이어져 있으므로, 틈을 이어 붙이지 않는 옛 방식은 그만큼(약 15%) 모자란다.
        DetectionResult oldMode = IMP.detectWalls(black, new Params(105, 2, 28, 44));
        Plan oldPlan = IMP.toPlan(oldMode, 10, 150, 2400);
        check("옛 수동 모드(105, 2): 검정 벽은 그대로 찾되 문·창 자리는 끊긴 채 (재현율 " + pct(recall(oldPlan))
                        + " / 정확도 " + pct(precision(oldPlan)) + ")",
                oldMode.usedThreshold() == 105 && recall(oldPlan) >= 0.8 && precision(oldPlan) >= 0.95
                        && recall(oldPlan) < recall(IMP.toPlan(det, 10, 150, 2400, PlanOptions.all())));

        // 벽 정보는 스케일에만 비례한다: 같은 이미지를 2배 스케일로 해석하면 방 면적이 4배
        Plan doubled = IMP.toPlan(det, 20, 150, 2400, PlanOptions.all());
        double a1 = totalRoomArea(IMP.toPlan(det, 10, 150, 2400, PlanOptions.all()));
        double a2 = totalRoomArea(doubled);
        check("스케일 2배 → 방 면적 합 4배 (" + String.format("%.1f → %.1f", a1, a2) + " m²)",
                a1 > 0 && Math.abs(a2 / a1 - 4.0) < 0.15);

        // ---- 입력이 이상해도 죽지 않는다 ----
        BufferedImage blank = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D bg = blank.createGraphics();
        bg.setColor(Color.WHITE);
        bg.fillRect(0, 0, 400, 300);
        bg.dispose();
        check("백지: 벽 0개, 예외 없음", noThrow(() -> IMP.toPlan(IMP.detectWalls(blank, Params.defaults()), 10, 150, 2400, PlanOptions.all()))
                && IMP.toPlan(IMP.detectWalls(blank, Params.defaults()), 10, 150, 2400, PlanOptions.all()).getWalls().isEmpty());
        BufferedImage allBlack = new BufferedImage(300, 300, BufferedImage.TYPE_INT_RGB);
        check("완전 검정: 예외 없음", noThrow(() -> IMP.toPlan(IMP.detectWalls(allBlack, Params.defaults()), 10, 150, 2400, PlanOptions.all())));
        BufferedImage tiny = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        check("8×8 이미지: 예외 없음", noThrow(() -> IMP.toPlan(IMP.detectWalls(tiny, Params.defaults()), 10, 150, 2400, PlanOptions.all())));
        BufferedImage argb = new BufferedImage(600, 400, BufferedImage.TYPE_INT_ARGB);   // 전부 투명
        check("투명 PNG: 흰 바탕으로 보고 벽 0개", noThrow(() -> IMP.detectWalls(argb, Params.defaults()))
                && IMP.detectWalls(argb, Params.defaults()).segments().isEmpty());
        BufferedImage wide = SyntheticPlanImage.render(5, SyntheticPlanImage.Style.black());   // 2280×1680 → 1200px 로 줄여서 처리
        DetectionResult wideDet = IMP.detectWalls(wide, Params.defaults());
        double mmPerNorm = 5.0 / wideDet.scaleFromOriginal();
        Plan widePlan = IMP.toPlan(wideDet, mmPerNorm, 150, 2400, PlanOptions.all());
        check("큰 이미지(2280px): 1200px 로 줄여 처리, 문 9개 · 방 4개 (축척 " + String.format("%.2f", mmPerNorm) + " mm/px)",
                wideDet.scaleFromOriginal() < 0.6 && widePlan.getOpenings().size() == 9 && widePlan.getRooms().size() == 4);

        System.out.println(failures == 0 ? "\n모든 검사 통과 (" + checks + "개)" : "\n실패 " + failures + "건 / " + checks + "개");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 한 장을 끝까지 돌려서 벽 · 두께 · 문/창문 · 방을 정답과 비교한다. */
    private static void full(String name, BufferedImage img, double mmPerPx, double thickTolMm) {
        System.out.println("\n[" + name + "]");
        DetectionResult det = IMP.detectWalls(img, Params.defaults());
        Plan plan = IMP.toPlan(det, mmPerPx, 150, 2400, PlanOptions.all());

        double rec = recall(plan);
        double prec = precision(plan);
        check("벽 재현율 " + pct(rec) + " / 정확도 " + pct(prec) + " (벽 " + plan.getWalls().size() + "개, 임계값 "
                + det.usedThreshold() + ", 침식 " + det.usedErodeRadius() + ")", rec >= 0.96 && prec >= 0.96);

        // 벽 두께: 외벽 240, 내벽 120
        double[] ext = thicknessOf(plan, true), in = thicknessOf(plan, false);
        check("벽 두께: 외벽 " + fmt(ext) + " (정답 240±" + (int) thickTolMm + "), 내벽 " + fmt(in) + " (정답 120±" + (int) thickTolMm + ")",
                ext.length > 0 && in.length > 0
                        && Math.abs(median(ext) - SyntheticPlanImage.EXT) <= thickTolMm
                        && Math.abs(median(in) - SyntheticPlanImage.INT) <= thickTolMm);

        // 문/창문
        List<double[]> truth = SyntheticPlanImage.truthOpenings();
        int matched = 0, typeOk = 0;
        boolean[] used = new boolean[plan.getOpenings().size()];
        for (double[] t : truth) {
            for (int i = 0; i < plan.getOpenings().size(); i++) {
                if (used[i]) continue;
                Opening o = plan.getOpenings().get(i);
                Point2D c = o.wall().pointAt(o.offset() + o.width() / 2);
                if (Math.hypot(c.x() - t[0], c.y() - t[1]) <= 350) {
                    used[i] = true;
                    matched++;
                    if ((t[2] == 1) == (o.type() == Opening.Type.WINDOW)) typeOk++;
                    break;
                }
            }
        }
        long doors = plan.getOpenings().stream().filter(o -> o.type() == Opening.Type.DOOR).count();
        long wins = plan.getOpenings().size() - doors;
        check("문/창문: 위치가 맞는 것 " + matched + "/9, 종류까지 맞는 것 " + typeOk + "/9 (인식 문 " + doors + " · 창 " + wins + ")",
                matched == 9 && typeOk == 9 && plan.getOpenings().size() == 9);

        // 방
        double[] areas = plan.getRooms().stream().mapToDouble(r -> r.area() / 1_000_000.0).sorted().toArray();
        double[] want = SyntheticPlanImage.truthRoomAreasM2();
        boolean roomsOk = areas.length == want.length;
        for (int i = 0; roomsOk && i < want.length; i++) roomsOk = Math.abs(areas[i] - want[i]) <= 0.8;
        check("방 " + areas.length + "개, 면적 " + Arrays.toString(round1(areas)) + " (정답 " + Arrays.toString(want) + ")", roomsOk);
    }

    // ---- 평가 도우미 ----

    private static List<double[]> segs(Plan plan) {
        List<double[]> out = new ArrayList<>();
        for (Wall w : plan.getWalls()) out.add(new double[]{w.start().x(), w.start().y(), w.end().x(), w.end().y()});
        return out;
    }

    private static double recall(Plan plan) {
        return coverage(SyntheticPlanImage.truthWalls(), segs(plan), 150);
    }

    private static double precision(Plan plan) {
        return coverage(segs(plan), SyntheticPlanImage.truthWalls(), 150);
    }

    /** from 의 선분을 50mm 간격으로 찍어, 그 점이 to 의 어느 선분에든 tol(mm) 안에 있는 비율. */
    private static double coverage(List<double[]> from, List<double[]> to, double tol) {
        int total = 0, hit = 0;
        for (double[] f : from) {
            double len = Math.hypot(f[2] - f[0], f[3] - f[1]);
            int n = Math.max(1, (int) Math.ceil(len / 50));
            for (int i = 0; i <= n; i++) {
                double t = (double) i / n;
                double x = f[0] + (f[2] - f[0]) * t, y = f[1] + (f[3] - f[1]) * t;
                total++;
                for (double[] c : to) {
                    if (Line2D.ptSegDist(c[0], c[1], c[2], c[3], x, y) <= tol) { hit++; break; }
                }
            }
        }
        return total == 0 ? 0 : (double) hit / total;
    }

    /** 외벽(건물 테두리 위에 있는 벽) 또는 내벽의 두께들. */
    private static double[] thicknessOf(Plan plan, boolean exterior) {
        double pad = SyntheticPlanImage.PAD_MM;
        List<Double> out = new ArrayList<>();
        for (Wall w : plan.getWalls()) {
            Point2D m = w.start().midpoint(w.end());
            double d = Math.min(Math.min(Math.abs(m.x() - pad), Math.abs(m.x() - (pad + SyntheticPlanImage.W))),
                    Math.min(Math.abs(m.y() - pad), Math.abs(m.y() - (pad + SyntheticPlanImage.H))));
            if ((d < 150) == exterior) out.add(w.thickness());
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        return s[s.length / 2];
    }

    private static double totalRoomArea(Plan p) {
        double sum = 0;
        for (Room r : p.getRooms()) sum += r.area() / 1_000_000.0;
        return sum;
    }

    private static String fmt(double[] v) {
        if (v.length == 0) return "없음";
        double[] s = v.clone();
        Arrays.sort(s);
        return (int) median(s) + "mm(" + v.length + "개)";
    }

    private static double[] round1(double[] v) {
        double[] r = new double[v.length];
        for (int i = 0; i < v.length; i++) r[i] = Math.round(v[i] * 10) / 10.0;
        return r;
    }

    private static String pct(double v) {
        return String.format("%.1f%%", v * 100);
    }

    private static boolean noThrow(Runnable r) {
        try {
            r.run();
            return true;
        } catch (RuntimeException ex) {
            System.out.println("       예외: " + ex);
            return false;
        }
    }

    private static void check(String name, boolean ok) {
        checks++;
        System.out.println((ok ? "[OK]   " : "[FAIL] ") + name);
        if (!ok) failures++;
    }
}
