package com.roomplanner;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 시험용 합성 평면도: 10 m × 7 m, 방 4개(28 / 21 / 10.5 / 10.5 m²), 문 4개 + 창문 5개.
 * 모든 좌표는 mm. 이미지 안에서는 PAD_MM 만큼 안쪽에서 건물이 시작한다.
 *
 * <p>실제 평면도처럼 벽은 칠한 띠, 창문은 가는 이중(삼중)선, 문은 문짝 + 1/4 원호로 그린다.
 * clutter 를 켜면 치수선·글자·가구 윤곽 같은 얇은 선도 함께 그린다 (벽으로 오인하면 안 되는 것들).
 */
final class SyntheticPlanImage {
    private SyntheticPlanImage() { }

    static final double W = 10000, H = 7000, PAD_MM = 700;
    static final double EXT = 240, INT = 120;

    /** 벽 중심선 {x1, y1, x2, y2, 두께}. */
    static final double[][] WALLS = {
            {0, 0, W, 0, EXT}, {W, 0, W, H, EXT}, {W, H, 0, H, EXT}, {0, H, 0, 0, EXT},
            {4000, 0, 4000, H, INT},          // 왼쪽 방 | 오른쪽
            {4000, 3500, W, 3500, INT},       // 오른쪽 위 | 아래
            {7000, 3500, 7000, H, INT},       // 오른쪽 아래 둘로
    };

    /** 개구부 {중심x, 중심y, 폭, 세로벽이면 1, 창문이면 1, 문이 열리는 쪽(+1/-1), 벽 두께}. */
    static final double[][] OPENINGS = {
            {1600, 0, 1200, 0, 1, 0, EXT},      // 위쪽 외벽 창 ×3
            {5700, 0, 1400, 0, 1, 0, EXT},
            {8700, 0, 1400, 0, 1, 0, EXT},
            {0, 3200, 1400, 1, 1, 0, EXT},      // 왼쪽 외벽 창
            {8700, H, 1400, 0, 1, 0, EXT},      // 아래쪽 외벽 창
            {1950, H, 900, 0, 0, -1, EXT},      // 현관문 (위=안쪽으로 열림)
            {4000, 1450, 900, 1, 0, -1, INT},   // 왼쪽 방으로 열림
            {5450, 3500, 900, 0, 0, -1, INT},   // 오른쪽 위 방으로 열림
            {7000, 4950, 900, 1, 0, -1, INT},   // 왼쪽(가운데) 방으로 열림
    };

    /** 방 사각형 {x, y, 폭, 높이} — 파스텔 색칠용이자 면적 정답 (m²: 28 / 21 / 10.5 / 10.5). */
    static final double[][] ROOMS = {
            {0, 0, 4000, H}, {4000, 0, 6000, 3500}, {4000, 3500, 3000, 3500}, {7000, 3500, 3000, 3500},
    };
    private static final int[] PASTEL = {0xFCE4D6, 0xE2EFDA, 0xDDEBF7, 0xFFF2CC};

    record Style(int wallRgb, boolean pastel, boolean clutter) {
        static Style black() { return new Style(0x000000, false, true); }
    }

    /** mmPerPx 가 작을수록 크고 선명한 그림. 10 → 1140×840 px. */
    static BufferedImage render(double mmPerPx, Style st) {
        double s = 1.0 / mmPerPx;
        int w = (int) Math.round((W + 2 * PAD_MM) * s);
        int h = (int) Math.round((H + 2 * PAD_MM) * s);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.scale(s, s);                 // 이제부터 mm 단위로 그린다
        g.translate(PAD_MM, PAD_MM);   // 건물 좌표 (0,0) = 바깥 왼쪽 위 벽 중심선 교차점

        if (st.pastel()) {
            for (int i = 0; i < ROOMS.length; i++) {
                g.setColor(new Color(PASTEL[i % PASTEL.length]));
                g.fill(new Rectangle2D.Double(ROOMS[i][0], ROOMS[i][1], ROOMS[i][2], ROOMS[i][3]));
            }
        }

        Color wallColor = new Color(st.wallRgb());
        g.setColor(wallColor);
        for (double[] wl : WALLS) {
            double t = wl[4];
            if (wl[1] == wl[3]) {
                g.fill(new Rectangle2D.Double(Math.min(wl[0], wl[2]) - t / 2, wl[1] - t / 2, Math.abs(wl[2] - wl[0]) + t, t));
            } else {
                g.fill(new Rectangle2D.Double(wl[0] - t / 2, Math.min(wl[1], wl[3]) - t / 2, t, Math.abs(wl[3] - wl[1]) + t));
            }
        }

        // 문/창문 자리를 뚫는다 (색칠한 바닥이 아닌 흰색으로).
        for (double[] o : OPENINGS) {
            double cx = o[0], cy = o[1], ow = o[2], t = o[6];
            g.setColor(Color.WHITE);
            if (o[3] == 0) g.fill(new Rectangle2D.Double(cx - ow / 2, cy - t / 2 - 5, ow, t + 10));
            else g.fill(new Rectangle2D.Double(cx - t / 2 - 5, cy - ow / 2, t + 10, ow));
        }

        // 창문: 얇은 평행선 3줄 / 문: 문짝 + 1/4 원호
        Color ink = new Color(st.wallRgb() == 0 ? 0x000000 : 0x202020);
        g.setColor(ink);
        for (double[] o : OPENINGS) {
            double cx = o[0], cy = o[1], ow = o[2], t = o[6];
            boolean vertical = o[3] == 1;
            boolean window = o[4] == 1;
            if (window) {
                g.setStroke(new BasicStroke((float) (1.5 * mmPerPx)));
                double[] offs = {-t / 2 + 0.75 * mmPerPx, 0, t / 2 - 0.75 * mmPerPx};
                for (double off : offs) {
                    if (!vertical) g.draw(new Line2D.Double(cx - ow / 2, cy + off, cx + ow / 2, cy + off));
                    else g.draw(new Line2D.Double(cx + off, cy - ow / 2, cx + off, cy + ow / 2));
                }
            } else {
                double side = o[5];
                double hx = vertical ? cx : cx - ow / 2;     // 경첩(문이 붙은 쪽 기둥)
                double hy = vertical ? cy - ow / 2 : cy;
                double ux = vertical ? 0 : 1, uy = vertical ? 1 : 0;     // 벽을 따라 건너편 기둥 방향
                double vx = vertical ? side : 0, vy = vertical ? 0 : side; // 열리는 쪽
                g.setStroke(new BasicStroke((float) (2.0 * mmPerPx)));
                g.draw(new Line2D.Double(hx, hy, hx + ow * vx, hy + ow * vy));
                g.setStroke(new BasicStroke((float) (1.5 * mmPerPx)));
                Path2D.Double arc = new Path2D.Double();
                for (int i = 0; i <= 24; i++) {
                    double a = Math.toRadians(90.0 * i / 24);
                    double px = hx + ow * (Math.cos(a) * ux + Math.sin(a) * vx);
                    double py = hy + ow * (Math.cos(a) * uy + Math.sin(a) * vy);
                    if (i == 0) arc.moveTo(px, py); else arc.lineTo(px, py);
                }
                g.draw(arc);
            }
        }

        if (st.clutter()) drawClutter(g, mmPerPx);

        g.dispose();
        return img;
    }

    /** 치수선(가는 선 + 눈금 + 숫자), 방 이름 글자, 가구 윤곽선 — 모두 벽보다 훨씬 얇다. */
    private static void drawClutter(Graphics2D g, double mmPerPx) {
        g.setColor(new Color(0x303030));
        g.setStroke(new BasicStroke((float) (1.0 * mmPerPx)));
        g.draw(new Line2D.Double(0, -450, W, -450));
        g.draw(new Line2D.Double(0, -600, 0, -300));
        g.draw(new Line2D.Double(W, -600, W, -300));
        g.draw(new Line2D.Double(-450, 0, -450, H));
        g.draw(new Line2D.Double(-600, 0, -300, 0));
        g.draw(new Line2D.Double(-600, H, -300, H));
        g.draw(new Line2D.Double(4000, -450, 4000, -330));
        g.draw(new Line2D.Double(4000, H + 330, 4000, H + 450));
        g.draw(new Line2D.Double(0, H + 450, W, H + 450));

        Font f = new Font("Malgun Gothic", Font.PLAIN, 1).deriveFont((float) (16 * mmPerPx));
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics();
        String top = "10000";
        g.drawString(top, (float) (W / 2 - fm.stringWidth(top) / 2.0), (float) (-450 - 40));
        String bottom = "10000";
        g.drawString(bottom, (float) (W / 2 - fm.stringWidth(bottom) / 2.0), (float) (H + 450 + fm.getAscent() + 40));
        g.drawString("7000", (float) (-450 - fm.stringWidth("7000") - 60), (float) (H / 2));

        g.setColor(new Color(0x505050));
        String[] names = {"침실", "거실", "주방", "욕실"};
        double[][] at = {{1700, 6300}, {6600, 3000}, {5200, 6600}, {8300, 6600}};
        for (int i = 0; i < names.length; i++) g.drawString(names[i], (float) at[i][0], (float) at[i][1]);

        g.setStroke(new BasicStroke((float) (1.5 * mmPerPx)));
        g.setColor(new Color(0x404040));
        g.draw(new Rectangle2D.Double(600, 900, 1600, 2000));          // 침대
        g.draw(new Rectangle2D.Double(900, 900, 450, 350));            // 베개
        g.draw(new Rectangle2D.Double(4800, 600, 2000, 900));          // 소파
        g.draw(new Ellipse2D.Double(5000, 4600, 1000, 1000));          // 식탁
        g.draw(new Rectangle2D.Double(7600, 4000, 600, 400));          // 세면대
    }

    /** JPEG 로 한 번 압축했다 읽어 노이즈를 만든다. */
    static BufferedImage jpeg(BufferedImage src, float quality) throws IOException {
        ImageWriter wr = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = wr.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(quality);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bos)) {
            wr.setOutput(out);
            wr.write(null, new IIOImage(src, null, null), p);
        }
        wr.dispose();
        return ImageIO.read(new ByteArrayInputStream(bos.toByteArray()));
    }

    // ---- 정답 (이미지 mm 좌표 = 건물 좌표 + PAD_MM) ----

    static List<double[]> truthWalls() {
        List<double[]> out = new ArrayList<>();
        for (double[] w : WALLS) out.add(new double[]{w[0] + PAD_MM, w[1] + PAD_MM, w[2] + PAD_MM, w[3] + PAD_MM});
        return out;
    }

    /** {중심x, 중심y, 창문이면 1}. */
    static List<double[]> truthOpenings() {
        List<double[]> out = new ArrayList<>();
        for (double[] o : OPENINGS) out.add(new double[]{o[0] + PAD_MM, o[1] + PAD_MM, o[4]});
        return out;
    }

    /** 방 면적 정답 (m²), 작은 것부터. */
    static double[] truthRoomAreasM2() {
        double[] a = new double[ROOMS.length];
        for (int i = 0; i < ROOMS.length; i++) a[i] = ROOMS[i][2] * ROOMS[i][3] / 1_000_000.0;
        java.util.Arrays.sort(a);
        return a;
    }
}
