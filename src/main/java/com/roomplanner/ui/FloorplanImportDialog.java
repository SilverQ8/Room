package com.roomplanner.ui;

import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;
import com.roomplanner.service.FloorplanImageImporter;
import com.roomplanner.service.FloorplanImageImporter.DetectionResult;
import com.roomplanner.service.FloorplanImageImporter.Params;
import com.roomplanner.service.FloorplanImageImporter.PixelSegment;
import com.roomplanner.service.FloorplanImageImporter.PlanOptions;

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
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 평면도 이미지(PNG/JPG)를 불러와 벽 · 문/창문 · 방을 자동으로 인식하고,
 * 두 점 스케일 보정 후 도면(Plan)에 적용하는 다이얼로그.
 *
 * <p>밝기 기준과 선 굵기는 기본으로 이미지를 보고 자동으로 정한다(끄면 슬라이더로 직접 조절).
 * 미리보기에는 실제로 적용될 결과(벽 두께, 문/창문 위치, 방 영역)가 그대로 그려진다.
 */
public class FloorplanImportDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x16, 0x1b, 0x22);
    private static final Color PANEL_BG = new Color(0x21, 0x26, 0x2d);
    private static final Color BORDER_COLOR = new Color(0x38, 0x41, 0x4d);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x8b, 0x94, 0x9e);
    private static final Color ACCENT_BLUE = new Color(0x58, 0xa6, 0xff);
    private static final Color WALL_PREVIEW_COLOR = new Color(0x3f, 0xb9, 0x50);
    private static final Color DOOR_COLOR = new Color(0xff, 0x8c, 0x1a);
    private static final Color WINDOW_COLOR = new Color(0x2d, 0xb6, 0xff);
    private static final String FONT = "Malgun Gothic";

    public interface ApplyHandler {
        void onApply(Plan detectedPlan, BufferedImage bgImage, double bgWidthMm, double bgHeightMm, boolean attachBg);
    }

    private final FloorplanImageImporter importer = new FloorplanImageImporter();
    private final ApplyHandler applyHandler;

    private BufferedImage originalImage;
    private DetectionResult detectionResult;
    /** 지금 설정으로 만들어 본 결과. 미리보기에 그려지고, [적용]을 누르면 이 내용이 도면이 된다. */
    private Plan previewPlan;
    private String previewNote = "";
    private double mmPerNormPx = 15.0; // 기본 추정 스케일 (1px = 15mm)
    /** 코드가 슬라이더 값을 바꾸는 중에는 다시 인식하지 않는다. */
    private boolean syncing = false;

    // 인식 컨트롤
    private final JCheckBox autoCheck = new JCheckBox("밝기·선 굵기 자동 설정 (권장)", true);
    private final JSlider lumSlider = new JSlider(20, 240, 105);
    private final JSlider erodeSlider = new JSlider(1, 5, 2);
    private final JSlider minLenSlider = new JSlider(15, 80, 28);
    private final JLabel lumLabel = new JLabel();
    private final JLabel erodeLabel = new JLabel();
    private final JLabel minLenLabel = new JLabel();
    private final JCheckBox networkCheck = new JCheckBox("이어진 벽만 남기기 (글자 제거)", true);

    // 자동 만들기 컨트롤
    private final JCheckBox thickCheck = new JCheckBox("벽 두께를 도면에서 재서 쓰기", true);
    private final JCheckBox openingCheck = new JCheckBox("문·창문 자동 배치", true);
    private final JCheckBox roomCheck = new JCheckBox("방 자동 만들기", true);

    private final JSpinner wallThickSpinner = new JSpinner(new SpinnerNumberModel(150, 50, 500, 10));
    private final JSpinner wallHeightSpinner = new JSpinner(new SpinnerNumberModel(2400, 1000, 5000, 100));
    private final JCheckBox bgOverlayCheck = new JCheckBox("배경에 평면도 이미지 깔기 (수정용)", true);

    private final JLabel statusLabel = new JLabel("평면도 이미지 파일(JPG/PNG)을 선택해 주세요.");
    private final JButton calibrateBtn = new JButton("기준 길이로 스케일 맞추기 (2점 클릭)");
    private final JButton applyBtn = new JButton("도면에 적용");
    private final PreviewCanvas previewCanvas = new PreviewCanvas();

    // 2점 스케일 보정 상태
    private boolean calibratingScale = false;
    private Point scalePt1 = null;
    private Point scalePt2 = null;

    public FloorplanImportDialog(JFrame parent, ApplyHandler applyHandler) {
        super(parent, "평면도 이미지 자동 인식 (벽·문·창문·방)", true);
        this.applyHandler = applyHandler;

        setSize(1120, 780);
        setMinimumSize(new Dimension(900, 600));
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout());
        getContentPane().setBackground(BG_DARK);

        add(buildTopToolbar(), BorderLayout.NORTH);
        add(previewCanvas, BorderLayout.CENTER);
        add(buildRightControlPanel(), BorderLayout.EAST);
        add(buildBottomBar(), BorderLayout.SOUTH);

        applyBtn.setEnabled(false);
        calibrateBtn.setEnabled(false);
        syncControlStates();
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

        JLabel title = new JLabel("평면도 이미지 자동 인식");
        title.setFont(new Font(FONT, Font.BOLD, 16));
        title.setForeground(ACCENT_BLUE);

        JLabel sub = new JLabel("굵은 벽체와 문·창문·방을 자동으로 찾습니다. 글자·치수선·가구는 무시합니다. "
                + "[기준 길이로 스케일 맞추기]를 누르면 실제 치수(mm)로 정확히 변환됩니다.");
        sub.setFont(new Font(FONT, Font.PLAIN, 12));
        sub.setForeground(TEXT_MUTED);

        titleBox.add(title);
        titleBox.add(Box.createVerticalStrut(3));
        titleBox.add(sub);

        JButton openBtn = new JButton("이미지 파일 선택...");
        openBtn.setFont(new Font(FONT, Font.BOLD, 12));
        openBtn.setBackground(ACCENT_BLUE);
        openBtn.setForeground(Color.BLACK);
        openBtn.setFocusPainted(false);
        openBtn.setPreferredSize(new Dimension(150, 34));
        openBtn.addActionListener(e -> chooseImageFile());

        top.add(titleBox, BorderLayout.WEST);
        top.add(openBtn, BorderLayout.EAST);
        return top;
    }

    /** 오른쪽 설정 패널의 내용. 너비는 뷰포트에 맞추고 높이가 모자라면 스크롤된다. */
    private static final class SidePanel extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) {
            return Math.max(16, r.height - 32);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private JScrollPane buildRightControlPanel() {
        SidePanel side = new SidePanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(PANEL_BG);
        side.setBorder(new EmptyBorder(14, 14, 14, 14));

        refreshSliderLabels();   // 라벨 높이를 글자 기준으로 잡으려면 글이 먼저 있어야 한다

        // ---- 1. 벽체 인식 ----
        side.add(sectionTitle("1. 벽체 인식"));
        side.add(Box.createVerticalStrut(6));
        styleCheck(autoCheck, "어두운 정도와 얇은 선의 굵기를 이미지를 보고 자동으로 정합니다. "
                + "검정·회색 벽, 색칠한 도면 모두 대응합니다. 결과가 이상할 때만 끄고 직접 조절하세요.");
        side.add(autoCheck);
        side.add(Box.createVerticalStrut(6));

        side.add(sliderBlock(lumLabel, lumSlider));
        side.add(sliderBlock(erodeLabel, erodeSlider));
        side.add(sliderBlock(minLenLabel, minLenSlider));

        styleCheck(networkCheck, "서로 이어지거나 한 줄로 이어지는 벽만 남기고, 떨어져 있는 큰 글자·기둥·화살표를 버립니다. "
                + "건물이 두 동으로 떨어져 있으면 끄세요.");
        side.add(networkCheck);

        // ---- 2. 자동으로 만들 것 ----
        side.add(Box.createVerticalStrut(14));
        side.add(sectionTitle("2. 자동으로 만들 것"));
        side.add(Box.createVerticalStrut(6));
        styleCheck(thickCheck, "벽 두께를 이미지에서 직접 재서 외벽·내벽을 따로 적용합니다. 끄면 아래 '벽 두께' 하나로 통일합니다.");
        styleCheck(openingCheck, "벽이 끊긴 자리(0.5~3.2 m)를 이어 붙이고, 문 호(arc)나 이중선 모양을 보고 문/창문을 구분합니다.");
        styleCheck(roomCheck, "벽으로 완전히 닫힌 공간(0.8 m² 이상)을 방으로 만듭니다. 이름은 '방 1, 방 2…'입니다.");
        side.add(thickCheck);
        side.add(openingCheck);
        side.add(roomCheck);
        side.add(Box.createVerticalStrut(4));
        side.add(hint("방 이름·문 종류는 적용한 뒤 도면에서 고칠 수 있습니다."));

        // ---- 3. 실제 치수 및 벽 규격 ----
        side.add(Box.createVerticalStrut(14));
        side.add(sectionTitle("3. 실제 치수 및 벽 규격"));
        side.add(Box.createVerticalStrut(8));

        calibrateBtn.setFont(new Font(FONT, Font.BOLD, 12));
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
        tLbl.setFont(new Font(FONT, Font.PLAIN, 12));
        JLabel hLbl = new JLabel("벽 높이(mm):");
        hLbl.setForeground(TEXT_LIGHT);
        hLbl.setFont(new Font(FONT, Font.PLAIN, 12));
        wallThickSpinner.setToolTipText("두께 실측을 켜면 쓰이지 않습니다(실측에 실패한 벽의 기본값으로만 쓰임).");

        spinGrid.add(tLbl);
        spinGrid.add(wallThickSpinner);
        spinGrid.add(hLbl);
        spinGrid.add(wallHeightSpinner);
        side.add(spinGrid);

        side.add(Box.createVerticalStrut(12));
        styleCheck(bgOverlayCheck, "적용 후 편집 화면에 원본 평면도를 흐리게 깔아 두고 보면서 고칠 수 있게 합니다.");
        side.add(bgOverlayCheck);

        side.add(Box.createVerticalGlue());

        // 리스너: 벽 인식 설정이 바뀌면 다시 인식, 나머지는 결과만 다시 만든다.
        autoCheck.addActionListener(e -> { syncControlStates(); runDetection(); });
        networkCheck.addActionListener(e -> runDetection());
        lumSlider.addChangeListener(e -> {
            refreshSliderLabels();
            if (!syncing && !lumSlider.getValueIsAdjusting()) runDetection();
        });
        erodeSlider.addChangeListener(e -> {
            refreshSliderLabels();
            if (!syncing && !erodeSlider.getValueIsAdjusting()) runDetection();
        });
        minLenSlider.addChangeListener(e -> {
            refreshSliderLabels();
            if (!syncing && !minLenSlider.getValueIsAdjusting()) runDetection();
        });
        thickCheck.addActionListener(e -> { syncControlStates(); rebuildPreview(); });
        openingCheck.addActionListener(e -> rebuildPreview());
        roomCheck.addActionListener(e -> rebuildPreview());
        wallThickSpinner.addChangeListener(e -> rebuildPreview());
        wallHeightSpinner.addChangeListener(e -> rebuildPreview());

        JScrollPane sp = new JScrollPane(side, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, BORDER_COLOR));
        sp.getViewport().setBackground(PANEL_BG);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setPreferredSize(new Dimension(320, 0));
        return sp;
    }

    private JPanel buildBottomBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBackground(PANEL_BG);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR),
                new EmptyBorder(10, 16, 10, 16)
        ));

        statusLabel.setFont(new Font(FONT, Font.BOLD, 12));
        statusLabel.setForeground(TEXT_LIGHT);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);

        applyBtn.setFont(new Font(FONT, Font.BOLD, 12));
        applyBtn.setBackground(WALL_PREVIEW_COLOR);
        applyBtn.setForeground(Color.BLACK);
        applyBtn.setFocusPainted(false);
        applyBtn.setPreferredSize(new Dimension(130, 32));
        applyBtn.addActionListener(e -> applyToPlan());

        JButton cancelBtn = new JButton("취소");
        cancelBtn.setFont(new Font(FONT, Font.PLAIN, 12));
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
        l.setFont(new Font(FONT, Font.BOLD, 13));
        l.setForeground(ACCENT_BLUE);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JLabel hint(String text) {
        JLabel l = new JLabel("<html><body style='width:250px'>" + text + "</body></html>");
        l.setFont(new Font(FONT, Font.PLAIN, 11));
        l.setForeground(TEXT_MUTED);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private void styleCheck(JCheckBox c, String tip) {
        c.setOpaque(false);
        c.setForeground(TEXT_LIGHT);
        c.setFont(new Font(FONT, Font.PLAIN, 12));
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setFocusPainted(false);
        c.setToolTipText(tip);
    }

    private JPanel sliderBlock(JLabel label, JSlider slider) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);

        label.setFont(new Font(FONT, Font.PLAIN, 12));
        label.setForeground(TEXT_LIGHT);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        // 글이 길어져도 잘리지 않게 패널 폭까지 늘어날 수 있도록 한다 (높이는 글 높이 그대로).
        label.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(18, label.getPreferredSize().height)));

        slider.setOpaque(false);
        slider.setAlignmentX(Component.LEFT_ALIGNMENT);

        p.add(label);
        p.add(slider);
        p.add(Box.createVerticalStrut(8));
        return p;
    }

    /** 자동 설정/두께 실측 체크 상태에 맞춰 슬라이더·스피너를 켜고 끈다. */
    private void syncControlStates() {
        boolean auto = autoCheck.isSelected();
        lumSlider.setEnabled(!auto);
        erodeSlider.setEnabled(!auto);
        wallThickSpinner.setEnabled(!thickCheck.isSelected());
        refreshSliderLabels();
    }

    private void refreshSliderLabels() {
        boolean auto = autoCheck.isSelected();
        int usedThr = detectionResult == null ? -1 : detectionResult.usedThreshold();
        int usedEro = detectionResult == null ? -1 : detectionResult.usedErodeRadius();
        lumLabel.setText(auto
                ? "어두움 임계값: 자동" + (usedThr > 0 ? " (이 도면 → " + usedThr + ")" : "")
                : "어두움 임계값 (검정 벽 범위): " + lumSlider.getValue());
        erodeLabel.setText(auto
                ? "얇은 선 제거 강도: 자동" + (usedEro > 0 ? " (이 도면 → " + usedEro + ")" : "")
                : "얇은 선 제거 강도 (치수선·가구 무시): " + erodeSlider.getValue());
        minLenLabel.setText("최소 벽 길이 (px): " + minLenSlider.getValue());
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
            loadImageDirectly(loaded);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "파일 열기 실패:\n" + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    public void loadImageDirectly(BufferedImage img) {
        this.originalImage = img;
        // 초기 축척: 전체 가로 폭을 약 14,000 mm로 가정
        this.mmPerNormPx = 14000.0 / Math.min(1200.0, Math.max(img.getWidth(), img.getHeight()));
        this.scalePt1 = null;
        this.scalePt2 = null;
        runDetection();
        calibrateBtn.setEnabled(true);
        applyBtn.setEnabled(detectionResult != null);
    }

    private void runDetection() {
        if (originalImage == null) return;
        boolean auto = autoCheck.isSelected();
        Params p = new Params(
                auto ? FloorplanImageImporter.AUTO : lumSlider.getValue(),
                auto ? FloorplanImageImporter.AUTO : erodeSlider.getValue(),
                minLenSlider.getValue(), 44, networkCheck.isSelected());
        Cursor before = getCursor();
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        try {
            detectionResult = importer.detectWalls(originalImage, p);
        } finally {
            setCursor(before);
        }
        if (auto) showUsedValuesOnSliders();
        refreshSliderLabels();
        rebuildPreview();
    }

    /** 자동 모드에서 실제로 쓴 값을 슬라이더에 보여 준다 (수동으로 바꿀 때 출발점이 된다). */
    private void showUsedValuesOnSliders() {
        syncing = true;
        try {
            int thr = detectionResult.usedThreshold();
            int ero = detectionResult.usedErodeRadius();
            if (thr > 0) lumSlider.setValue(Math.max(lumSlider.getMinimum(), Math.min(lumSlider.getMaximum(), thr)));
            if (ero > 0) erodeSlider.setValue(Math.max(erodeSlider.getMinimum(), Math.min(erodeSlider.getMaximum(), ero)));
        } finally {
            syncing = false;
        }
    }

    private PlanOptions currentOptions() {
        return new PlanOptions(thickCheck.isSelected(), openingCheck.isSelected(), roomCheck.isSelected());
    }

    /** 지금 설정으로 Plan 을 만든다. 문·방 인식이 예외를 내면 벽만이라도 돌려준다. */
    private Plan buildPlan() {
        double thick = ((Number) wallThickSpinner.getValue()).doubleValue();
        double height = ((Number) wallHeightSpinner.getValue()).doubleValue();
        previewNote = "";
        try {
            return importer.toPlan(detectionResult, mmPerNormPx, thick, height, currentOptions());
        } catch (RuntimeException ex) {
            previewNote = "문·방 자동 인식 중 오류(" + ex.getClass().getSimpleName() + ") → 벽만 적용합니다.";
            return importer.toPlan(detectionResult, mmPerNormPx, thick, height, PlanOptions.wallsOnly());
        }
    }

    private void rebuildPreview() {
        if (detectionResult == null) return;
        previewPlan = buildPlan();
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
        if (detectionResult == null || previewPlan == null) return;
        statusLabel.setForeground(TEXT_LIGHT);

        int doors = 0, windows = 0;
        for (Opening o : previewPlan.getOpenings()) {
            if (o.type() == Opening.Type.DOOR) doors++; else windows++;
        }
        StringBuilder l1 = new StringBuilder("인식 결과: 벽 ").append(previewPlan.getWalls().size()).append("개");
        if (openingCheck.isSelected()) l1.append(" · 문 ").append(doors).append("개 · 창문 ").append(windows).append("개");
        if (roomCheck.isSelected()) l1.append(" · 방 ").append(previewPlan.getRooms().size()).append("개");

        int thr = detectionResult.usedThreshold();
        String thrText = thr > 0 ? "밝기 기준 " + thr + (autoCheck.isSelected() ? "(자동)" : "(수동)") : "";
        String l2 = String.format("%s%s현재 축척: 1px = %.2f mm (예상 전체 폭 %.1f m)",
                thrText, thrText.isEmpty() ? "" : " · ", mmPerNormPx,
                detectionResult.normalizedImage().getWidth() * mmPerNormPx / 1000.0);
        if (!previewNote.isEmpty()) l2 = l2 + " · " + previewNote;

        statusLabel.setText("<html>" + l1 + "<br>" + l2 + "</html>");
    }

    private void applyToPlan() {
        if (detectionResult == null) return;
        Plan plan = buildPlan();
        if (plan.getWalls().isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "인식된 벽이 없습니다.\n'밝기·선 굵기 자동 설정'을 끄고 어두움 임계값을 올리거나, 최소 벽 길이를 줄여 보세요.",
                    "적용할 벽 없음", JOptionPane.WARNING_MESSAGE);
            return;
        }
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
                        // 축척이 바뀌면 mm 로 재는 것(문 폭 범위, 방 면적, 벽 두께)이 달라지므로 결과를 다시 만든다.
                        rebuildPreview();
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
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            if (detectionResult == null) {
                g.setColor(TEXT_MUTED);
                g.setFont(new Font(FONT, Font.PLAIN, 14));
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
            drawScale = Math.max(0.05, Math.min(sx, sy));
            int wPx = (int) Math.round(img.getWidth() * drawScale);
            int hPx = (int) Math.round(img.getHeight() * drawScale);
            drawX = (getWidth() - wPx) * 0.5;
            drawY = (getHeight() - hPx) * 0.5;

            g.drawImage(img, (int) drawX, (int) drawY, wPx, hPx, null);

            if (previewPlan != null) {
                paintPlanOverlay(g);
                paintLegend(g);
            } else {
                paintRawSegments(g);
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

        /** 아직 Plan 이 없을 때(드문 경우): 인식된 벽 선분만 그린다. */
        private void paintRawSegments(Graphics2D g) {
            g.setColor(new Color(0x3f, 0xb9, 0x50, 210));
            for (PixelSegment seg : detectionResult.segments()) {
                float strokePx = (float) Math.max(2.5, seg.thickPx() * drawScale * 0.65);
                g.setStroke(new BasicStroke(strokePx, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(
                        drawX + seg.x1() * drawScale, drawY + seg.y1() * drawScale,
                        drawX + seg.x2() * drawScale, drawY + seg.y2() * drawScale));
            }
        }

        /** 적용될 결과(방 → 벽 → 문/창문 → 방 이름)를 이미지 위에 그린다. mm → 화면 px 는 drawScale / mmPerNormPx. */
        private void paintPlanOverlay(Graphics2D g) {
            double k = drawScale / mmPerNormPx;

            for (Room r : previewPlan.getRooms()) {
                List<Point2D> c = r.getCorners();
                if (c.size() < 3) continue;
                Path2D.Double path = new Path2D.Double();
                for (int i = 0; i < c.size(); i++) {
                    double x = drawX + c.get(i).x() * k;
                    double y = drawY + c.get(i).y() * k;
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                path.closePath();
                g.setColor(new Color((r.getFillRgb() & 0xFFFFFF) | (120 << 24), true));
                g.fill(path);
            }

            g.setColor(new Color(0x3f, 0xb9, 0x50, 175));
            for (Wall w : previewPlan.getWalls()) {
                float t = (float) Math.max(2.5, w.thickness() * k);
                g.setStroke(new BasicStroke(t, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
                g.draw(new Line2D.Double(
                        drawX + w.start().x() * k, drawY + w.start().y() * k,
                        drawX + w.end().x() * k, drawY + w.end().y() * k));
            }

            for (Opening o : previewPlan.getOpenings()) {
                Wall w = o.wall();
                Point2D a = w.pointAt(o.offset());
                Point2D b = w.pointAt(o.endOffset());
                float t = (float) Math.max(5.0, w.thickness() * k + 2.0);
                g.setColor(o.type() == Opening.Type.DOOR ? DOOR_COLOR : WINDOW_COLOR);
                g.setStroke(new BasicStroke(t, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
                g.draw(new Line2D.Double(
                        drawX + a.x() * k, drawY + a.y() * k,
                        drawX + b.x() * k, drawY + b.y() * k));
            }

            g.setFont(new Font(FONT, Font.BOLD, 12));
            FontMetrics fm = g.getFontMetrics();
            for (Room r : previewPlan.getRooms()) {
                Point2D c = r.centroid();
                String l1 = r.getName();
                String l2 = String.format("%.1f m²", r.area() / 1_000_000.0);
                drawHaloText(g, fm, l1, drawX + c.x() * k, drawY + c.y() * k - 2);
                drawHaloText(g, fm, l2, drawX + c.x() * k, drawY + c.y() * k + fm.getHeight() - 2);
            }
        }

        private void drawHaloText(Graphics2D g, FontMetrics fm, String s, double cx, double baseline) {
            int x = (int) Math.round(cx - fm.stringWidth(s) / 2.0);
            int y = (int) Math.round(baseline);
            g.setColor(new Color(255, 255, 255, 230));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (dx != 0 || dy != 0) g.drawString(s, x + dx, y + dy);
                }
            }
            g.setColor(new Color(0x10, 0x20, 0x40));
            g.drawString(s, x, y);
        }

        /** 왼쪽 위에 색깔 범례. */
        private void paintLegend(Graphics2D g) {
            List<String> names = new ArrayList<>();
            List<Color> colors = new ArrayList<>();
            names.add("벽");
            colors.add(WALL_PREVIEW_COLOR);
            if (openingCheck.isSelected()) {
                names.add("문");
                colors.add(DOOR_COLOR);
                names.add("창문");
                colors.add(WINDOW_COLOR);
            }
            if (roomCheck.isSelected()) {
                names.add("방");
                colors.add(new Color(0xBD, 0xD7, 0xEE));
            }
            g.setFont(new Font(FONT, Font.PLAIN, 12));
            FontMetrics fm = g.getFontMetrics();
            int w = 10;
            for (String n : names) w += 16 + fm.stringWidth(n) + 12;
            int h = 24;
            g.setStroke(new BasicStroke(1f));
            g.setColor(new Color(0x16, 0x1b, 0x22, 215));
            g.fillRoundRect(6, 6, w, h, 8, 8);
            int x = 12;
            for (int i = 0; i < names.size(); i++) {
                g.setColor(colors.get(i));
                g.fillRect(x, 13, 12, 10);
                g.setColor(TEXT_LIGHT);
                g.drawString(names.get(i), x + 16, 22);
                x += 16 + fm.stringWidth(names.get(i)) + 12;
            }
        }
    }
}
