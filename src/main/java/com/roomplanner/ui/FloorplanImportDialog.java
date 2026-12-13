package com.roomplanner.ui;

import com.roomplanner.model.Plan;
import com.roomplanner.service.FloorplanImageImporter;
import com.roomplanner.service.FloorplanImageImporter.DetectionResult;
import com.roomplanner.service.FloorplanImageImporter.Params;
import com.roomplanner.service.FloorplanImageImporter.PixelSegment;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 평면도 이미지(PNG/JPG)를 불러와 굵은 검은 벽체를 자동 인식하고,
 * 두 점 스케일 보정 후 도면(Plan)에 적용하는 다이얼로그.
 */
public class FloorplanImportDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x16, 0x1b, 0x22);
    private static final Color PANEL_BG = new Color(0x21, 0x26, 0x2d);
    private static final Color BORDER_COLOR = new Color(0x38, 0x41, 0x4d);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x8b, 0x94, 0x9e);
    private static final Color ACCENT_BLUE = new Color(0x58, 0xa6, 0xff);
    private static final Color WALL_PREVIEW_COLOR = new Color(0x3f, 0xb9, 0x50);

    public interface ApplyHandler {
        void onApply(Plan detectedPlan, BufferedImage bgImage, double bgWidthMm, double bgHeightMm, boolean attachBg);
    }

    private final FloorplanImageImporter importer = new FloorplanImageImporter();
    private final ApplyHandler applyHandler;

    private BufferedImage originalImage;
    private DetectionResult detectionResult;
    private double mmPerNormPx = 15.0; // 기본 추정 스케일 (1px = 15mm)

    // 파라미터 컨트롤
    private final JSlider lumSlider = new JSlider(40, 180, 105);
    private final JSlider erodeSlider = new JSlider(1, 5, 2);
    private final JSlider minLenSlider = new JSlider(15, 80, 28);
    private final JSpinner wallThickSpinner = new JSpinner(new SpinnerNumberModel(150, 50, 500, 10));
    private final JSpinner wallHeightSpinner = new JSpinner(new SpinnerNumberModel(2400, 1000, 5000, 100));
    private final JCheckBox bgOverlayCheck = new JCheckBox("배경에 평면도 이미지 깔기 (문/창문 배치용)", true);

    private final JLabel statusLabel = new JLabel("평면도 이미지 파일(JPG/PNG)을 선택해 주세요.");
    private final JButton calibrateBtn = new JButton("기준 길이로 스케일 맞추기 (2점 클릭)");
    private final JButton applyBtn = new JButton("도면에 벽 적용");
    private final PreviewCanvas previewCanvas = new PreviewCanvas();

    // 2점 스케일 보정 상태
    private boolean calibratingScale = false;
    private Point scalePt1 = null;
    private Point scalePt2 = null;

    public FloorplanImportDialog(JFrame parent, ApplyHandler applyHandler) {
        super(parent, "평면도 이미지 자동 벽 인식", true);
        this.applyHandler = applyHandler;

        setSize(1080, 760);
        setMinimumSize(new Dimension(880, 600));
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout());
        getContentPane().setBackground(BG_DARK);

        add(buildTopToolbar(), BorderLayout.NORTH);
        add(previewCanvas, BorderLayout.CENTER);
        add(buildRightControlPanel(), BorderLayout.EAST);
        add(buildBottomBar(), BorderLayout.SOUTH);

        applyBtn.setEnabled(false);
        calibrateBtn.setEnabled(false);
    }

    private JPanel buildTopToolbar() {
        JPanel top = new JPanel(new BorderLayout(12, 0));
        top.setBackground(PANEL_BG);
        top.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR),
                new EmptyBorder(12, 16, 12, 16)
        ));

        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);

        JLabel title = new JLabel("평면도 이미지 자동 벽 인식");
        title.setFont(new Font("Malgun Gothic", Font.BOLD, 16));
        title.setForeground(ACCENT_BLUE);

        JLabel sub = new JLabel("평면도에서 굵은 벽체를 자동으로 추출합니다. [기준 길이로 스케일 맞추기]를 누르면 실제 치수(mm)로 정확히 변환됩니다.");
        sub.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        sub.setForeground(TEXT_MUTED);

        titleBox.add(title);
        titleBox.add(Box.createVerticalStrut(3));
        titleBox.add(sub);

        JButton openBtn = new JButton("이미지 파일 선택...");
        openBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        openBtn.setBackground(ACCENT_BLUE);
        openBtn.setForeground(Color.BLACK);
        openBtn.setFocusPainted(false);
        openBtn.setPreferredSize(new Dimension(150, 34));
        openBtn.addActionListener(e -> chooseImageFile());

        top.add(titleBox, BorderLayout.WEST);
        top.add(openBtn, BorderLayout.EAST);
        return top;
    }

    private JPanel buildRightControlPanel() {
        JPanel side = new JPanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(PANEL_BG);
        side.setPreferredSize(new Dimension(280, 0));
        side.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 0, BORDER_COLOR),
                new EmptyBorder(14, 14, 14, 14)
        ));

        side.add(sectionTitle("1. 벽체 인식 파라미터"));
        side.add(Box.createVerticalStrut(8));

        side.add(sliderBlock("어두움 임계값 (검정 벽 범위)", lumSlider));
        side.add(sliderBlock("얇은 선 제거 강도 (치수선·가구 무시)", erodeSlider));
        side.add(sliderBlock("최소 벽 길이 (px)", minLenSlider));

        lumSlider.addChangeListener(e -> { if (!lumSlider.getValueIsAdjusting()) runDetection(); });
        erodeSlider.addChangeListener(e -> { if (!erodeSlider.getValueIsAdjusting()) runDetection(); });
        minLenSlider.addChangeListener(e -> { if (!minLenSlider.getValueIsAdjusting()) runDetection(); });

        side.add(Box.createVerticalStrut(12));
        side.add(sectionTitle("2. 실제 치수 및 벽 규격"));
        side.add(Box.createVerticalStrut(8));

        calibrateBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        calibrateBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        calibrateBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        calibrateBtn.setFocusPainted(false);
        calibrateBtn.addActionListener(e -> startScaleCalibration());
        side.add(calibrateBtn);
        side.add(Box.createVerticalStrut(10));

        JPanel spinGrid = new JPanel(new GridLayout(2, 2, 6, 8));
        spinGrid.setOpaque(false);
        spinGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        spinGrid.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));

        JLabel tLbl = new JLabel("벽 두께(mm):");
        tLbl.setForeground(TEXT_LIGHT);
        tLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        JLabel hLbl = new JLabel("벽 높이(mm):");
        hLbl.setForeground(TEXT_LIGHT);
        hLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));

        spinGrid.add(tLbl);
        spinGrid.add(wallThickSpinner);
        spinGrid.add(hLbl);
        spinGrid.add(wallHeightSpinner);
        side.add(spinGrid);

        side.add(Box.createVerticalStrut(12));
        bgOverlayCheck.setOpaque(false);
        bgOverlayCheck.setForeground(TEXT_LIGHT);
        bgOverlayCheck.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        bgOverlayCheck.setAlignmentX(Component.LEFT_ALIGNMENT);
        side.add(bgOverlayCheck);

        side.add(Box.createVerticalGlue());
        return side;
    }

    private JPanel buildBottomBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBackground(PANEL_BG);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR),
                new EmptyBorder(10, 16, 10, 16)
        ));

        statusLabel.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        statusLabel.setForeground(TEXT_LIGHT);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);

        applyBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        applyBtn.setBackground(WALL_PREVIEW_COLOR);
        applyBtn.setForeground(Color.BLACK);
        applyBtn.setFocusPainted(false);
        applyBtn.setPreferredSize(new Dimension(130, 32));
        applyBtn.addActionListener(e -> applyToPlan());

        JButton cancelBtn = new JButton("취소");
        cancelBtn.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        cancelBtn.setPreferredSize(new Dimension(80, 32));
        cancelBtn.addActionListener(e -> dispose());

        btns.add(applyBtn);
        btns.add(cancelBtn);

        bar.add(statusLabel, BorderLayout.CENTER);
        bar.add(btns, BorderLayout.EAST);
        return bar;
    }

    private JLabel sectionTitle(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font("Malgun Gothic", Font.BOLD, 13));
        l.setForeground(ACCENT_BLUE);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JPanel sliderBlock(String title, JSlider slider) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel l = new JLabel(title + ": " + slider.getValue());
        l.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        l.setForeground(TEXT_LIGHT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);

        slider.setOpaque(false);
        slider.setAlignmentX(Component.LEFT_ALIGNMENT);
        slider.addChangeListener(e -> l.setText(title + ": " + slider.getValue()));

        p.add(l);
        p.add(slider);
        p.add(Box.createVerticalStrut(8));
        return p;
    }

    private void chooseImageFile() {
        JFileChooser fc = new JFileChooser();
        fc.setFileFilter(new FileNameExtensionFilter("평면도 이미지 (PNG, JPG, BMP)", "png", "jpg", "jpeg", "bmp"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        try {
            BufferedImage loaded = ImageIO.read(f);
            if (loaded == null) {
                JOptionPane.showMessageDialog(this, "이미지를 읽을 수 없습니다.", "오류", JOptionPane.ERROR_MESSAGE);
                return;
            }
            this.originalImage = loaded;
            // 초기 축척: 전체 가로 폭을 약 14,000 mm로 가정
            this.mmPerNormPx = 14000.0 / Math.min(1200.0, Math.max(loaded.getWidth(), loaded.getHeight()));
            runDetection();
            calibrateBtn.setEnabled(true);
            applyBtn.setEnabled(true);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "파일 열기 실패:\n" + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    public void loadImageDirectly(BufferedImage img) {
        this.originalImage = img;
        this.mmPerNormPx = 14000.0 / Math.min(1200.0, Math.max(img.getWidth(), img.getHeight()));
        runDetection();
        calibrateBtn.setEnabled(true);
        applyBtn.setEnabled(true);
    }

    private void runDetection() {
        if (originalImage == null) return;
        Params p = new Params(lumSlider.getValue(), erodeSlider.getValue(), minLenSlider.getValue(), 44);
        detectionResult = importer.detectWalls(originalImage, p);
        updateStatusText();
        previewCanvas.repaint();
    }

    private void startScaleCalibration() {
        calibratingScale = true;
        scalePt1 = null;
        scalePt2 = null;
        statusLabel.setForeground(new Color(0xf0, 0xc0, 0x50));
        statusLabel.setText("미리보기 이미지 위에서 실제 길이를 아는 두 점(예: 치수선 양 끝)을 차례로 클릭하세요.");
        previewCanvas.setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        previewCanvas.repaint();
    }

    private void updateStatusText() {
        if (detectionResult == null) return;
        statusLabel.setForeground(TEXT_LIGHT);
        statusLabel.setText(String.format("인식된 벽체: %d개   |   현재 축척: 1px = %.2f mm (예상 전체 폭 %.1f m)",
                detectionResult.segments().size(),
                mmPerNormPx,
                detectionResult.normalizedImage().getWidth() * mmPerNormPx / 1000.0));
    }

    private void applyToPlan() {
        if (detectionResult == null) return;
        double thick = ((Number) wallThickSpinner.getValue()).doubleValue();
        double height = ((Number) wallHeightSpinner.getValue()).doubleValue();
        Plan plan = importer.toPlan(detectionResult, mmPerNormPx, thick, height);
        BufferedImage norm = detectionResult.normalizedImage();
        double bgW = norm.getWidth() * mmPerNormPx;
        double bgH = norm.getHeight() * mmPerNormPx;
        applyHandler.onApply(plan, norm, bgW, bgH, bgOverlayCheck.isSelected());
        dispose();
    }

    private final class PreviewCanvas extends JPanel {
        private double drawX, drawY, drawScale = 1.0;

        PreviewCanvas() {
            setBackground(BG_DARK);
            setBorder(new LineBorder(BORDER_COLOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!calibratingScale || detectionResult == null) return;
                    BufferedImage img = detectionResult.normalizedImage();
                    int ix = (int) Math.round((e.getX() - drawX) / drawScale);
                    int iy = (int) Math.round((e.getY() - drawY) / drawScale);
                    if (ix < 0 || iy < 0 || ix >= img.getWidth() || iy >= img.getHeight()) return;

                    if (scalePt1 == null) {
                        scalePt1 = new Point(ix, iy);
                        statusLabel.setText("첫 번째 점 선택 완료. 두 번째 끝점을 클릭하세요.");
                        repaint();
                    } else {
                        scalePt2 = new Point(ix, iy);
                        double distPx = scalePt1.distance(scalePt2);
                        if (distPx < 5) {
                            JOptionPane.showMessageDialog(FloorplanImportDialog.this, "두 점이 너무 가깝습니다.");
                            scalePt1 = null;
                            scalePt2 = null;
                            repaint();
                            return;
                        }
                        calibratingScale = false;
                        setCursor(Cursor.getDefaultCursor());
                        repaint();

                        String input = JOptionPane.showInputDialog(FloorplanImportDialog.this,
                                "선택한 구간의 실제 길이(mm)를 입력하세요 (예: 11935):", "실측 길이 입력",
                                JOptionPane.QUESTION_MESSAGE);
                        if (input != null && !input.isBlank()) {
                            try {
                                double realMm = Double.parseDouble(input.trim());
                                if (realMm > 0) {
                                    mmPerNormPx = realMm / distPx;
                                }
                            } catch (NumberFormatException ignored) {}
                        }
                        updateStatusText();
                        repaint();
                    }
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            if (detectionResult == null) {
                g.setColor(TEXT_MUTED);
                g.setFont(new Font("Malgun Gothic", Font.PLAIN, 14));
                String msg = "우측 상단 [이미지 파일 선택...] 버튼을 눌러 평면도 이미지를 불러오세요.";
                int w = g.getFontMetrics().stringWidth(msg);
                g.drawString(msg, (getWidth() - w) / 2, getHeight() / 2);
                g.dispose();
                return;
            }

            BufferedImage img = detectionResult.normalizedImage();
            int pad = 16;
            double sx = (double) (getWidth() - pad * 2) / img.getWidth();
            double sy = (double) (getHeight() - pad * 2) / img.getHeight();
            drawScale = Math.min(sx, sy);
            int wPx = (int) Math.round(img.getWidth() * drawScale);
            int hPx = (int) Math.round(img.getHeight() * drawScale);
            drawX = (getWidth() - wPx) * 0.5;
            drawY = (getHeight() - hPx) * 0.5;

            g.drawImage(img, (int) drawX, (int) drawY, wPx, hPx, null);

            // 인식된 벽 선분 오버레이
            g.setColor(new Color(0x3f, 0xb9, 0x50, 210));
            for (PixelSegment seg : detectionResult.segments()) {
                float strokePx = (float) Math.max(2.5, seg.thickPx() * drawScale * 0.65);
                g.setStroke(new BasicStroke(strokePx, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(
                        drawX + seg.x1() * drawScale, drawY + seg.y1() * drawScale,
                        drawX + seg.x2() * drawScale, drawY + seg.y2() * drawScale));
            }

            // 스케일 보정 2점 표시
            if (scalePt1 != null) {
                int x1 = (int) Math.round(drawX + scalePt1.x * drawScale);
                int y1 = (int) Math.round(drawY + scalePt1.y * drawScale);
                g.setColor(Color.RED);
                g.fillOval(x1 - 5, y1 - 5, 10, 10);
                if (scalePt2 != null) {
                    int x2 = (int) Math.round(drawX + scalePt2.x * drawScale);
                    int y2 = (int) Math.round(drawY + scalePt2.y * drawScale);
                    g.fillOval(x2 - 5, y2 - 5, 10, 10);
                    g.setStroke(new BasicStroke(2f));
                    g.drawLine(x1, y1, x2, y2);
                }
            }

            g.dispose();
        }
    }
}
