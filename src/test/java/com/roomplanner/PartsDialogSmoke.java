package com.roomplanner;

import com.roomplanner.model.BoxPart;
import com.roomplanner.model.Furniture;
import com.roomplanner.ui.PartsFurnitureDialog;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 부품 조립 창을 실제로 띄워서 끌기·복사·생성을 이벤트로 시험하고 화면을 PNG로 저장한다.
 * 사용법: java ... com.roomplanner.PartsDialogSmoke [출력 폴더]
 */
public class PartsDialogSmoke {
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "smoke-out");
        Files.createDirectories(out);

        SwingUtilities.invokeAndWait(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
            com.roomplanner.ui.UiFonts.install();
        });

        JFrame[] owner = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> owner[0] = new JFrame());

        // ---- 1) 의자 예시로 열기, 끌기, 복사, 생성
        Furniture[] created = new Furniture[1];
        boolean[] advanced = {false};
        PartsFurnitureDialog[] dlg = new PartsFurnitureDialog[1];
        SwingUtilities.invokeAndWait(() -> dlg[0] = new PartsFurnitureDialog(owner[0], f -> created[0] = f, () -> advanced[0] = true));
        SwingUtilities.invokeLater(() -> dlg[0].setVisible(true));   // 모달이라 막히므로 따로 띄운다
        Thread.sleep(1500);

        check("처음엔 의자 예시: 부품 6개", dlg[0].partsSnapshot().size() == 6);
        check("처음엔 형상이 만들어져 있음", dlg[0].currentShape() != null && !dlg[0].currentShape().isEmpty());
        capture(dlg[0], out.resolve("p1-chair.png"));

        List<JPanel> views = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> collect(dlg[0], views));
        check("앞모습/윗모습 그림 2개", views.size() == 2);
        JPanel front = views.get(0), top = views.get(1);

        // 좌판을 앞모습에서 끌기 (오른쪽 위로)
        BoxPart seatBefore = dlg[0].partsSnapshot().get(0);
        Rectangle seatRect = rectOf(front, seatBefore);
        Point from = new Point(seatRect.x + seatRect.width / 2, seatRect.y + seatRect.height / 2);
        mouse(front, MouseEvent.MOUSE_PRESSED, from);
        mouse(front, MouseEvent.MOUSE_DRAGGED, new Point(from.x + 30, from.y - 20));
        mouse(front, MouseEvent.MOUSE_RELEASED, new Point(from.x + 30, from.y - 20));
        BoxPart seatAfter = dlg[0].partsSnapshot().get(0);
        check("앞모습에서 끌면 X가 늘고 Z가 오른다 (" + seatBefore.x + "," + seatBefore.z + " → " + seatAfter.x + "," + seatAfter.z + ")",
                seatAfter.x > seatBefore.x && seatAfter.z > seatBefore.z && Math.abs(seatAfter.y - seatBefore.y) < 1e-9);

        // 윗모습에서 끌면 Y만 바뀌어야 한다 (아래로 끌면 앞쪽으로)
        Rectangle seatRectTop = rectOf(top, seatAfter);
        Point fromTop = new Point(seatRectTop.x + seatRectTop.width / 2, seatRectTop.y + seatRectTop.height / 2);
        mouse(top, MouseEvent.MOUSE_PRESSED, fromTop);
        mouse(top, MouseEvent.MOUSE_DRAGGED, new Point(fromTop.x, fromTop.y + 20));
        mouse(top, MouseEvent.MOUSE_RELEASED, new Point(fromTop.x, fromTop.y + 20));
        BoxPart seatTop = dlg[0].partsSnapshot().get(0);
        check("윗모습에서 아래로 끌면 Y가 는다 (" + seatAfter.y + " → " + seatTop.y + ")",
                seatTop.y > seatAfter.y && Math.abs(seatTop.x - seatAfter.x) < 1e-9 && Math.abs(seatTop.z - seatAfter.z) < 1e-9);

        // 다리 하나 고른 뒤 좌우 대칭 복사 / 복제 / 삭제
        int n0 = dlg[0].partsSnapshot().size();
        click(dlg[0], "좌우 대칭");
        check("좌우 대칭 복사: 부품 +1", dlg[0].partsSnapshot().size() == n0 + 1);
        click(dlg[0], "복제");
        check("복제: 부품 +1", dlg[0].partsSnapshot().size() == n0 + 2);
        click(dlg[0], "삭제");
        click(dlg[0], "삭제");
        check("삭제 2번: 원래 개수", dlg[0].partsSnapshot().size() == n0);

        // 책장 예시로 바꾸고 화면 저장
        SwingUtilities.invokeAndWait(() -> dlg[0].loadPreset("책장"));
        check("책장 예시: 부품 8개", dlg[0].partsSnapshot().size() == 8);
        capture(dlg[0], out.resolve("p2-shelf.png"));
        SwingUtilities.invokeAndWait(() -> dlg[0].loadPreset("의자"));

        click(dlg[0], "도면에 가구 바로 생성");
        Thread.sleep(300);
        check("생성: 가구가 전달됨", created[0] != null && created[0].getType() == Furniture.Type.CUSTOM
                && created[0].getCustomShape() != null && !created[0].getCustomShape().isEmpty());
        check("생성: 이름/크기 (의자 500×500×850)", created[0] != null && "의자".equals(created[0].getName())
                && Math.abs(created[0].getWidth() - 500) < 1e-9 && Math.abs(created[0].getDepth() - 500) < 1e-9
                && Math.abs(created[0].getHeight() - 850) < 1e-9);
        check("생성 후 창이 닫힘", !dlg[0].isVisible());

        // ---- 2) 고급 버튼: 창이 닫히고 콜백이 불린다
        PartsFurnitureDialog[] dlg2 = new PartsFurnitureDialog[1];
        SwingUtilities.invokeAndWait(() -> dlg2[0] = new PartsFurnitureDialog(owner[0], f -> { }, () -> advanced[0] = true));
        SwingUtilities.invokeLater(() -> dlg2[0].setVisible(true));
        Thread.sleep(800);
        click(dlg2[0], "전개도로 그리기 (고급)");
        Thread.sleep(300);
        check("고급 버튼: 콜백 호출 + 창 닫힘", advanced[0] && !dlg2[0].isVisible());

        // ---- 3) 부품을 모두 지우면 생성 버튼이 꺼진다
        PartsFurnitureDialog[] dlg3 = new PartsFurnitureDialog[1];
        Furniture[] none = new Furniture[1];
        SwingUtilities.invokeAndWait(() -> dlg3[0] = new PartsFurnitureDialog(owner[0], f -> none[0] = f, () -> { }));
        SwingUtilities.invokeLater(() -> dlg3[0].setVisible(true));
        Thread.sleep(800);
        for (int i = 0; i < 8; i++) click(dlg3[0], "삭제");
        check("모두 삭제: 부품 0개", dlg3[0].partsSnapshot().isEmpty() && dlg3[0].currentShape() == null);
        click(dlg3[0], "도면에 가구 바로 생성");
        check("부품이 없으면 생성되지 않음", none[0] == null);
        SwingUtilities.invokeAndWait(dlg3[0]::dispose);

        SwingUtilities.invokeAndWait(owner[0]::dispose);
        System.out.println(failures == 0 ? "\n모든 검사 통과" : "\n실패 " + failures + "건");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void collect(Container c, List<JPanel> out) {
        for (Component child : c.getComponents()) {
            if (child instanceof JPanel p && p.getClass().getSimpleName().equals("OrthoView")) out.add(p);
            if (child instanceof Container cc) collect(cc, out);
        }
    }

    private static Rectangle rectOf(JPanel view, BoxPart part) throws Exception {
        Method m = view.getClass().getDeclaredMethod("rectOf", BoxPart.class);
        m.setAccessible(true);
        Rectangle[] r = new Rectangle[1];
        SwingUtilities.invokeAndWait(() -> {
            try { r[0] = (Rectangle) m.invoke(view, part); } catch (Exception e) { throw new RuntimeException(e); }
        });
        return r[0];
    }

    private static void mouse(JPanel view, int id, Point p) throws Exception {
        SwingUtilities.invokeAndWait(() -> view.dispatchEvent(new MouseEvent(view, id, System.currentTimeMillis(),
                id == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK, p.x, p.y, 1, false, MouseEvent.BUTTON1)));
    }

    private static void click(Container root, String buttonText) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JButton b = findButton(root, buttonText);
            if (b == null) throw new IllegalStateException("버튼 없음: " + buttonText);
            if (b.isEnabled()) b.doClick(0);
        });
    }

    private static JButton findButton(Container c, String text) {
        for (Component child : c.getComponents()) {
            if (child instanceof JButton b && text.equals(b.getText())) return b;
            if (child instanceof Container cc) {
                JButton r = findButton(cc, text);
                if (r != null) return r;
            }
        }
        return null;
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
