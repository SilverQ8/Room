package com.roomplanner;

import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.ui.FloorplanImportDialog;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 평면도 이미지 인식 창을 실제로 띄워서 자동 설정 · 문/창문/방 옵션 · 미리보기 · 적용을 시험하고 화면을 PNG 로 저장한다.
 * 사용법: java ... com.roomplanner.FloorplanDialogSmoke [출력 폴더]
 */
public class FloorplanDialogSmoke {
    private static int failures = 0;

    private static final String AUTO = "밝기·선 굵기 자동 설정 (권장)";
    private static final String THICK = "벽 두께를 도면에서 재서 쓰기";
    private static final String OPEN = "문·창문 자동 배치";
    private static final String ROOM = "방 자동 만들기";

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "smoke-out");
        Files.createDirectories(out);

        SwingUtilities.invokeAndWait(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
            com.roomplanner.ui.UiFonts.install();
        });
        JFrame[] owner = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> owner[0] = new JFrame());

        Plan[] applied = new Plan[1];
        boolean[] attach = new boolean[1];
        double[] bgSize = new double[2];
        FloorplanImportDialog[] dlg = new FloorplanImportDialog[1];
        SwingUtilities.invokeAndWait(() -> dlg[0] = new FloorplanImportDialog(owner[0], (plan, img, w, h, a) -> {
            applied[0] = plan;
            attach[0] = a;
            bgSize[0] = w;
            bgSize[1] = h;
        }));
        SwingUtilities.invokeLater(() -> dlg[0].setVisible(true));   // 모달이라 막히므로 따로 띄운다
        Thread.sleep(1200);

        // ---- 이미지를 넣기 전
        check("처음엔 [도면에 적용]이 꺼져 있다", !button(dlg[0], "도면에 적용").isEnabled());
        check("처음엔 스케일 맞추기 버튼이 꺼져 있다", !button(dlg[0], "기준 길이로 스케일 맞추기 (2점 클릭)").isEnabled());
        check("자동 설정이 기본으로 켜져 있다", checkbox(dlg[0], AUTO).isSelected());
        check("두께 실측 · 문/창문 · 방이 기본으로 켜져 있다",
                checkbox(dlg[0], THICK).isSelected() && checkbox(dlg[0], OPEN).isSelected() && checkbox(dlg[0], ROOM).isSelected());
        List<JSlider> sliders = new ArrayList<>();
        collect(dlg[0], JSlider.class, sliders);
        check("슬라이더 3개 (밝기·선 굵기·최소 길이)", sliders.size() == 3);
        check("자동이면 밝기·선 굵기 슬라이더는 꺼지고 최소 길이만 켜져 있다",
                !sliders.get(0).isEnabled() && !sliders.get(1).isEnabled() && sliders.get(2).isEnabled());
        List<JSpinner> spinners = new ArrayList<>();
        collect(dlg[0], JSpinner.class, spinners);
        check("두께 실측이 켜져 있으면 '벽 두께' 입력은 꺼져 있다", spinners.size() == 2 && !spinners.get(0).isEnabled() && spinners.get(1).isEnabled());

        // ---- 이미지를 넣으면 바로 인식된다
        BufferedImage img = SyntheticPlanImage.render(10, SyntheticPlanImage.Style.black());
        SwingUtilities.invokeAndWait(() -> dlg[0].loadImageDirectly(img));
        String st = status(dlg[0]);
        System.out.println("       상태줄: " + st);
        check("인식 결과: 문 4 · 창문 5 · 방 4", st.contains("문 4개") && st.contains("창문 5개") && st.contains("방 4개"));
        check("밝기 기준이 (자동)으로 표시된다", st.contains("(자동)"));
        check("슬라이더 이름에 이 도면에서 쓴 값이 보인다", labelStarting(dlg[0], "어두움 임계값: 자동 (이 도면 →") != null
                && labelStarting(dlg[0], "얇은 선 제거 강도: 자동 (이 도면 →") != null);
        check("이미지를 넣으면 [도면에 적용]과 스케일 버튼이 켜진다",
                button(dlg[0], "도면에 적용").isEnabled() && button(dlg[0], "기준 길이로 스케일 맞추기 (2점 클릭)").isEnabled());
        capture(dlg[0], out.resolve("floorplan-dialog-auto.png"));

        // ---- 옵션 토글은 다시 인식하지 않고 결과만 바꾼다
        click(dlg[0], OPEN);
        st = status(dlg[0]);
        check("문/창문 끄기: 상태줄에서 문·창문이 사라지고 방은 4개 그대로", !st.contains("문 ") && st.contains("방 4개"));
        click(dlg[0], ROOM);
        st = status(dlg[0]);
        check("방도 끄기: 벽 개수만 남는다", !st.contains("방 ") && st.contains("벽 "));
        click(dlg[0], OPEN);
        click(dlg[0], ROOM);
        st = status(dlg[0]);
        check("다시 켜면 원래대로", st.contains("문 4개") && st.contains("창문 5개") && st.contains("방 4개"));

        // ---- 자동 설정 끄기: 슬라이더가 켜지고 값이 이 도면에서 쓴 값으로 남는다
        int thrBefore = sliders.get(0).getValue();
        click(dlg[0], AUTO);
        check("자동 끄기: 밝기·선 굵기 슬라이더가 켜진다", sliders.get(0).isEnabled() && sliders.get(1).isEnabled());
        check("자동 끄기: 슬라이더 값은 자동으로 정했던 값(" + thrBefore + ")에서 시작", sliders.get(0).getValue() == thrBefore);
        st = status(dlg[0]);
        check("수동으로 바꿔도 같은 결과 (밝기 " + thrBefore + " 수동)", st.contains("(수동)") && st.contains("문 4개") && st.contains("방 4개"));
        capture(dlg[0], out.resolve("floorplan-dialog-manual.png"));
        click(dlg[0], AUTO);
        check("자동 다시 켜기: 슬라이더가 꺼진다", !sliders.get(0).isEnabled() && status(dlg[0]).contains("(자동)"));

        // ---- 두께 실측 끄기: '벽 두께' 입력이 켜지고 적용하면 모든 벽이 그 두께
        click(dlg[0], THICK);
        check("두께 실측 끄기: '벽 두께' 입력이 켜진다", spinners.get(0).isEnabled());
        SwingUtilities.invokeAndWait(() -> spinners.get(0).setValue(180));
        click(dlg[0], THICK);
        check("두께 실측 다시 켜기: 입력이 꺼진다", !spinners.get(0).isEnabled());

        // ---- 적용
        click(dlg[0], "도면에 적용");
        Thread.sleep(300);
        check("적용: 도면이 전달된다", applied[0] != null);
        if (applied[0] != null) {
            long doors = applied[0].getOpenings().stream().filter(o -> o.type() == Opening.Type.DOOR).count();
            check("적용된 도면: 벽 " + applied[0].getWalls().size() + " · 문 " + doors + " · 창문 "
                            + (applied[0].getOpenings().size() - doors) + " · 방 " + applied[0].getRooms().size(),
                    applied[0].getWalls().size() >= 7 && doors == 4 && applied[0].getOpenings().size() == 9
                            && applied[0].getRooms().size() == 4);
            check("적용된 방에는 이름과 색이 있다", applied[0].getRooms().stream()
                    .allMatch(r -> r.getName().startsWith("방 ") && r.getCorners().size() >= 4));
            // 기본 축척은 1px = 14000/1140 mm 이므로, 그림 속 벽 24px / 12px 은 약 295 / 147 mm 로 읽힌다 (실제 크기는 스케일을 맞추면 바뀐다).
            double mmPerPx = 14000.0 / 1140;
            // (내벽 147mm 는 10mm 단위로 반올림하면 150 이라 기본 입력값 150 과 우연히 같다 — 그래서 '두 종류가 함께 있는지'로 본다)
            var thicknesses = applied[0].getWalls().stream().map(w -> w.thickness()).distinct().sorted().toList();
            check("두께 실측 결과(외벽 약 " + (int) (24 * mmPerPx) + " / 내벽 약 " + (int) (12 * mmPerPx) + " mm)가 도면에 들어갔다 " + thicknesses,
                    thicknesses.size() == 2
                            && Math.abs(thicknesses.get(1) - 24 * mmPerPx) <= 30
                            && Math.abs(thicknesses.get(0) - 12 * mmPerPx) <= 30);
        }
        check("배경 깔기 기본 켜짐, 배경 크기 = 이미지 × 축척", attach[0] && Math.abs(bgSize[0] - img.getWidth() * 14000.0 / 1140) < 1.0);
        check("적용하면 창이 닫힌다", !dlg[0].isVisible());

        // ---- 두께 실측을 끄고 적용하면 입력값(180)이 모든 벽에 들어간다
        Plan[] applied2 = new Plan[1];
        FloorplanImportDialog[] dlg2 = new FloorplanImportDialog[1];
        SwingUtilities.invokeAndWait(() -> dlg2[0] = new FloorplanImportDialog(owner[0], (plan, i, w, h, a) -> applied2[0] = plan));
        SwingUtilities.invokeLater(() -> dlg2[0].setVisible(true));
        Thread.sleep(800);
        SwingUtilities.invokeAndWait(() -> dlg2[0].loadImageDirectly(img));
        click(dlg2[0], THICK);
        List<JSpinner> sp2 = new ArrayList<>();
        collect(dlg2[0], JSpinner.class, sp2);
        SwingUtilities.invokeAndWait(() -> sp2.get(0).setValue(180));
        click(dlg2[0], "도면에 적용");
        Thread.sleep(300);
        check("두께 실측 끄고 180 입력 → 모든 벽 180", applied2[0] != null && !applied2[0].getWalls().isEmpty()
                && applied2[0].getWalls().stream().allMatch(w -> w.thickness() == 180));

        // ---- 실제 도면 샘플 (samples 폴더에 이미지가 있으면): 예외 없이 인식·적용되는지 보고 화면을 저장한다.
        //      합성 도면과 달리 정답이 없으므로 '벽이 나오고 적용된다'까지만 확인한다.
        Path samples = Path.of("samples");
        if (Files.isDirectory(samples)) {
            List<Path> files = new ArrayList<>();
            try (var listing = Files.list(samples)) {
                listing.filter(p -> p.getFileName().toString().toLowerCase().matches(".*\\.(png|jpe?g|bmp)")).sorted().forEach(files::add);
            }
            for (Path f : files) {
                BufferedImage real = ImageIO.read(f.toFile());
                if (real == null) continue;
                Plan[] got = new Plan[1];
                FloorplanImportDialog[] dd = new FloorplanImportDialog[1];
                SwingUtilities.invokeAndWait(() -> dd[0] = new FloorplanImportDialog(owner[0], (plan, i, w, h, a) -> got[0] = plan));
                FloorplanImportDialog d = dd[0];
                SwingUtilities.invokeLater(() -> d.setVisible(true));
                Thread.sleep(700);
                SwingUtilities.invokeAndWait(() -> d.loadImageDirectly(real));
                String s = status(d);
                String base = f.getFileName().toString().replaceAll("\\.[^.]+$", "");
                System.out.println("       " + base + ": " + s);
                capture(d, out.resolve("floorplan-dialog-" + base + ".png"));
                click(d, "도면에 적용");
                Thread.sleep(300);
                check("실제 도면 " + f.getFileName() + ": 인식되고 적용된다 (벽 " + (got[0] == null ? 0 : got[0].getWalls().size()) + "개)",
                        got[0] != null && got[0].getWalls().size() >= 5 && !d.isVisible());
            }
        }

        SwingUtilities.invokeAndWait(owner[0]::dispose);
        System.out.println(failures == 0 ? "\n모든 검사 통과" : "\n실패 " + failures + "건");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ---- 도우미 ----

    private static <T extends Component> void collect(Container c, Class<T> type, List<T> out) throws Exception {
        SwingUtilities.invokeAndWait(() -> collectNow(c, type, out));
    }

    private static <T extends Component> void collectNow(Container c, Class<T> type, List<T> out) {
        for (Component child : c.getComponents()) {
            if (type.isInstance(child)) out.add(type.cast(child));
            if (child instanceof Container cc) collectNow(cc, type, out);
        }
    }

    private static JButton button(Container root, String text) throws Exception {
        List<JButton> all = new ArrayList<>();
        collect(root, JButton.class, all);
        for (JButton b : all) if (text.equals(b.getText())) return b;
        throw new IllegalStateException("버튼 없음: " + text);
    }

    private static JCheckBox checkbox(Container root, String text) throws Exception {
        List<JCheckBox> all = new ArrayList<>();
        collect(root, JCheckBox.class, all);
        for (JCheckBox b : all) if (text.equals(b.getText())) return b;
        throw new IllegalStateException("체크박스 없음: " + text);
    }

    private static JLabel labelStarting(Container root, String prefix) throws Exception {
        List<JLabel> all = new ArrayList<>();
        collect(root, JLabel.class, all);
        for (JLabel l : all) if (l.getText() != null && l.getText().startsWith(prefix)) return l;
        return null;
    }

    /** 아래쪽 상태줄 글 (HTML 태그를 뗀 것). */
    private static String status(Container root) throws Exception {
        JLabel l = labelStarting(root, "<html>인식 결과");
        return l == null ? "" : l.getText().replace("<html>", "").replace("</html>", "").replace("<br>", " | ");
    }

    private static void click(Container root, String text) throws Exception {
        AbstractButton b = null;
        List<AbstractButton> all = new ArrayList<>();
        collect(root, AbstractButton.class, all);
        for (AbstractButton x : all) if (text.equals(x.getText())) { b = x; break; }
        if (b == null) throw new IllegalStateException("버튼/체크박스 없음: " + text);
        AbstractButton target = b;
        SwingUtilities.invokeAndWait(() -> { if (target.isEnabled()) target.doClick(0); });
    }

    private static void capture(Component c, Path file) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            c.paint(g);
            g.dispose();
            try { ImageIO.write(img, "png", file.toFile()); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "[OK]   " : "[FAIL] ") + name);
        if (!ok) failures++;
    }
}
