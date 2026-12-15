package com.roomplanner.ui;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Geometry;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;
import com.roomplanner.service.PassageMotionPlanner;
import com.roomplanner.service.PassageMotionPlanner.CorridorPreset;
import com.roomplanner.service.PassageMotionPlanner.PostureMode;
import com.roomplanner.service.PassageMotionPlanner.SimFrame;
import com.roomplanner.service.PassageMotionPlanner.SimulationResult;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;

/**
 * 가구 문 통과 SE(2) 모션 플래너 시뮬레이션 다이얼로그 (2D CAD 포락선·간격 레이저 + 3D 입체 동시 뷰).
 */
public class PassageSimulationDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x14, 0x18, 0x20);
    private static final Color PANEL_BG = new Color(0x1e, 0x24, 0x2e);
    private static final Color CANVAS_BG = new Color(0x0d, 0x11, 0x17);
    private static final Color CARD_BG = new Color(0x16, 0x1b, 0x22);
    private static final Color BORDER_COLOR = new Color(0x38, 0x41, 0x4d);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x95, 0xa0, 0xad);
    private static final Color ACCENT_BLUE = new Color(0x58, 0xa6, 0xff);
    private static final Color COLOR_PASS = new Color(0x3f, 0xb9, 0x50);
    private static final Color COLOR_WARN = new Color(0xe3, 0xb3, 0x41);
    private static final Color COLOR_FAIL = new Color(0xf8, 0x51, 0x49);

    public enum ViewLayout {
        SPLIT("2D + 3D 동시 보기"),
        ONLY_2D("2D 평면 단독"),
        ONLY_3D("3D 입체 단독");

        public final String label;
        ViewLayout(String label) { this.label = label; }
    }

    private final JFrame ownerFrame;
    private final Plan plan;
    private final List<Furniture> furnitures;
    private final List<Opening> doors;
    private final PassageMotionPlanner planner = new PassageMotionPlanner();

    private final JComboBox<String> furnitureCombo = new JComboBox<>();
    private final JComboBox<String> doorCombo = new JComboBox<>();
    private final JComboBox<PostureMode> postureCombo = new JComboBox<>(PostureMode.values());
    private final JComboBox<CorridorPreset> corridorCombo = new JComboBox<>(CorridorPreset.values());
    private final JCheckBox includeOtherFurnCheck = new JCheckBox("다른 가구 장애물 포함", false);
    private final JCheckBox xrayWallsCheck = new JCheckBox("3D 벽 반투명 투시", true);
    private final JCheckBox showMoversCheck = new JCheckBox("운반 작업자 표시", true);
    private boolean reverseDirection = false;

    private ViewLayout currentLayout = ViewLayout.SPLIT;
    private final JPanel viewportHost = new JPanel(new BorderLayout());
    private final JSplitPane splitPane;
    private final Simulation2DCanvas canvas2D = new Simulation2DCanvas();
    private final Passage3DViewer viewer3D = new Passage3DViewer();

    private final JSlider timelineSlider = new JSlider(0, 129, 0);
    private final JLabel percentLabel = new JLabel("0%");
    private final JButton playBtn = createStyledButton("▶ 재생", ACCENT_BLUE, new Color(0x0d, 0x11, 0x17), 12, true);
    private final JButton resetBtn = createStyledButton("처음부터", new Color(0x32, 0x3b, 0x48), TEXT_LIGHT, 12, false);
    private final JComboBox<String> speedCombo = new JComboBox<>(new String[]{"0.6x 느리게", "1.0x 표준", "1.8x 빠르게"});
    private final JLabel livePhaseLabel = new JLabel("시뮬레이션 준비 완료");

    private final JPanel rootPanel = new JPanel(new BorderLayout());
    private final boolean embedded;
    private final Runnable onSwitchToTable;
    private final Runnable onBackToEditor;

    private SimulationResult currentResult;
    private int currentFrameIdx = 0;
    private Timer animTimer;
    private boolean isPlaying = false;
    private boolean autoPlayOnOpen = true;
    private boolean suppressSliderEvent = false;
    private boolean suppressComboEvent = false;

    public PassageSimulationDialog(JFrame parent, Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                   Furniture initialFurniture, Opening initialDoor) {
        this(parent, plan, furnitures, doors, initialFurniture, initialDoor, false, null, null);
    }

    public static PassageSimulationDialog createEmbedded(Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                                         Furniture initialFurniture, Opening initialDoor,
                                                         Runnable onSwitchToTable, Runnable onBackToEditor) {
        return new PassageSimulationDialog(null, plan, furnitures, doors, initialFurniture, initialDoor,
                true, onSwitchToTable, onBackToEditor);
    }

    private PassageSimulationDialog(JFrame parent, Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                    Furniture initialFurniture, Opening initialDoor,
                                    boolean embedded, Runnable onSwitchToTable, Runnable onBackToEditor) {
        super(parent, "가구 문 통과 모션 시뮬레이션 (2D + 3D)", !embedded);
        this.ownerFrame = parent;
        this.plan = plan;
        this.furnitures = furnitures;
        this.doors = doors;
        this.embedded = embedded;
        this.onSwitchToTable = onSwitchToTable;
        this.onBackToEditor = onBackToEditor;

        rootPanel.setBackground(BG_DARK);

        splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas2D, viewer3D);
        splitPane.setResizeWeight(0.50);
        splitPane.setDividerSize(6);
        splitPane.setBorder(null);
        splitPane.setBackground(BORDER_COLOR);

        populateSelectors(initialFurniture, initialDoor);

        rootPanel.add(buildHeaderPanel(), BorderLayout.NORTH);
        applyViewLayout(ViewLayout.SPLIT);
        rootPanel.add(viewportHost, BorderLayout.CENTER);
        rootPanel.add(buildBottomPlaybackBar(), BorderLayout.SOUTH);

        if (!embedded) {
            setSize(1220, 800);
            setMinimumSize(new Dimension(960, 650));
            setLocationRelativeTo(parent);
            setContentPane(rootPanel);
        }

        setupAnimationTimer();
        recomputeSimulation(true, true);

        if (!embedded) {
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowOpened(WindowEvent e) {
                    splitPane.setDividerLocation(0.50);
                    canvas2D.fitViewToDoor();
                    if (autoPlayOnOpen) {
                        startPlayback(); // 창이 열리면 즉시 부드럽게 자동 재생 시작
                    }
                }

                @Override
                public void windowClosing(WindowEvent e) {
                    stopPlayback();
                }
            });
        }
    }

    public JPanel getRootPanel() {
        return rootPanel;
    }

    public void onEmbeddedShown() {
        SwingUtilities.invokeLater(() -> {
            splitPane.setDividerLocation(0.50);
            canvas2D.fitViewToDoor();
            if (autoPlayOnOpen && !isPlaying) {
                startPlayback();
            }
        });
    }

    public void selectTarget(Furniture furn, Opening door) {
        boolean changed = false;
        suppressComboEvent = true;
        if (furn != null) {
            int fi = furnitures.indexOf(furn);
            if (fi >= 0 && furnitureCombo.getSelectedIndex() != fi) {
                furnitureCombo.setSelectedIndex(fi);
                changed = true;
            }
        }
        if (door != null) {
            int di = doors.indexOf(door);
            if (di >= 0 && doorCombo.getSelectedIndex() != di) {
                doorCombo.setSelectedIndex(di);
                changed = true;
            }
        }
        suppressComboEvent = false;
        if (changed) {
            recomputeSimulation(true, false);
        }
    }

    private void populateSelectors(Furniture initFurn, Opening initDoor) {
        suppressComboEvent = true;
        int fIdx = 0;
        for (int i = 0; i < furnitures.size(); i++) {
            Furniture f = furnitures.get(i);
            String name = (f.getName() != null && !f.getName().isBlank()) ? f.getName() : f.getType().label;
            furnitureCombo.addItem(String.format("%s (%.0f×%.0f×%.0f cm)",
                    name, f.getWidth() / 10.0, f.getDepth() / 10.0, f.getHeight() / 10.0));
            if (f == initFurn) fIdx = i;
        }
        furnitureCombo.setSelectedIndex(fIdx);

        int dIdx = 0;
        for (int i = 0; i < doors.size(); i++) {
            Opening d = doors.get(i);
            doorCombo.addItem(String.format("문 #%d (폭 %.0f × 높이 %.0f cm)", i + 1, d.width() / 10.0, d.height() / 10.0));
            if (d == initDoor) dIdx = i;
        }
        doorCombo.setSelectedIndex(dIdx);
        speedCombo.setSelectedIndex(1);
        suppressComboEvent = false;
    }

    private JPanel buildHeaderPanel() {
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setBackground(PANEL_BG);
        header.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR),
                new EmptyBorder(12, 16, 10, 16)
        ));

        // 1행: 타이틀 + 뷰 레이아웃 전환 + 전체 가구 판정표 버튼
        JPanel row1 = new JPanel(new BorderLayout(12, 0));
        row1.setOpaque(false);

        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);

        JLabel titleLbl = new JLabel("가구 문 통과 시뮬레이션 — SE(2) 형상 공간 경로 탐색");
        titleLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 16));
        titleLbl.setForeground(ACCENT_BLUE);

        JLabel subLbl = new JLabel("도면의 실제 벽체·문틀·복도 제약을 반영해 충돌 없는 최적 이동·회전 궤적을 계산합니다.");
        subLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        subLbl.setForeground(TEXT_MUTED);

        titleBox.add(titleLbl);
        titleBox.add(Box.createVerticalStrut(2));
        titleBox.add(subLbl);

        JPanel viewBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        viewBtns.setOpaque(false);

        JButton splitBtn = createStyledButton("2D + 3D 동시", new Color(0x26, 0x4f, 0x78), Color.WHITE, 12, true);
        JButton only2DBtn = createStyledButton("2D 평면 확대", new Color(0x32, 0x3b, 0x48), TEXT_LIGHT, 12, false);
        JButton only3DBtn = createStyledButton("3D 입체 확대", new Color(0x32, 0x3b, 0x48), TEXT_LIGHT, 12, false);

        Runnable refreshTabColors = () -> {
            splitBtn.putClientProperty("activeBg", currentLayout == ViewLayout.SPLIT ? new Color(0x26, 0x4f, 0x78) : new Color(0x32, 0x3b, 0x48));
            only2DBtn.putClientProperty("activeBg", currentLayout == ViewLayout.ONLY_2D ? new Color(0x26, 0x4f, 0x78) : new Color(0x32, 0x3b, 0x48));
            only3DBtn.putClientProperty("activeBg", currentLayout == ViewLayout.ONLY_3D ? new Color(0x26, 0x4f, 0x78) : new Color(0x32, 0x3b, 0x48));
            splitBtn.repaint();
            only2DBtn.repaint();
            only3DBtn.repaint();
        };

        splitBtn.addActionListener(e -> { applyViewLayout(ViewLayout.SPLIT); refreshTabColors.run(); });
        only2DBtn.addActionListener(e -> { applyViewLayout(ViewLayout.ONLY_2D); refreshTabColors.run(); });
        only3DBtn.addActionListener(e -> { applyViewLayout(ViewLayout.ONLY_3D); refreshTabColors.run(); });

        JButton summaryTableBtn = createStyledButton("전체 가구 판정표", new Color(0x23, 0x5c, 0x3b), Color.WHITE, 12, true);
        summaryTableBtn.addActionListener(e -> {
            stopPlayback();
            if (embedded && onSwitchToTable != null) {
                onSwitchToTable.run();
                return;
            }
            DoorPassageCheckDialog tableDlg = new DoorPassageCheckDialog(
                    ownerFrame, plan, furnitures, doors, getSelectedFurniture(), getSelectedDoor());
            tableDlg.setVisible(true);
        });

        viewBtns.add(splitBtn);
        viewBtns.add(only2DBtn);
        viewBtns.add(only3DBtn);
        if (!embedded) {
            viewBtns.add(Box.createHorizontalStrut(8));
            viewBtns.add(summaryTableBtn);
        }

        row1.add(titleBox, BorderLayout.WEST);
        row1.add(viewBtns, BorderLayout.EAST);

        // 2행: 시뮬레이션 조건 컨트롤 바
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 4));
        row2.setOpaque(false);

        styleCombo(furnitureCombo, 185);
        styleCombo(doorCombo, 168);
        styleCombo(postureCombo, 152);
        styleCombo(corridorCombo, 178);

        furnitureCombo.addActionListener(e -> { if (!suppressComboEvent) recomputeSimulation(true, true); });
        doorCombo.addActionListener(e -> { if (!suppressComboEvent) recomputeSimulation(true, true); });
        postureCombo.addActionListener(e -> { if (!suppressComboEvent) recomputeSimulation(false, true); });
        corridorCombo.addActionListener(e -> { if (!suppressComboEvent) recomputeSimulation(false, true); });

        JButton flipDirBtn = createStyledButton("방향 반전", new Color(0x32, 0x3b, 0x48), TEXT_LIGHT, 11, false);
        flipDirBtn.setPreferredSize(new Dimension(78, 28));
        flipDirBtn.addActionListener(e -> {
            reverseDirection = !reverseDirection;
            recomputeSimulation(true, true);
        });

        styleCheckBox(includeOtherFurnCheck);
        includeOtherFurnCheck.addActionListener(e -> recomputeSimulation(false, true));

        row2.add(createFieldLabel("가구:"));
        row2.add(furnitureCombo);
        row2.add(createFieldLabel("기준 문:"));
        row2.add(doorCombo);
        row2.add(flipDirBtn);
        row2.add(createFieldLabel("운반 자세:"));
        row2.add(postureCombo);
        row2.add(createFieldLabel("문 앞 조건:"));
        row2.add(corridorCombo);
        row2.add(includeOtherFurnCheck);

        header.add(row1);
        header.add(Box.createVerticalStrut(8));
        header.add(row2);
        return header;
    }

    private JPanel buildBottomPlaybackBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 8));
        bar.setBackground(PANEL_BG);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR),
                new EmptyBorder(10, 16, 12, 16)
        ));

        JPanel sliderRow = new JPanel(new BorderLayout(10, 0));
        sliderRow.setOpaque(false);

        JLabel tlTitle = createFieldLabel("진행 타임라인:");
        timelineSlider.setOpaque(false);
        timelineSlider.setBackground(PANEL_BG);
        timelineSlider.setForeground(ACCENT_BLUE);
        timelineSlider.addChangeListener(e -> {
            if (!suppressSliderEvent && currentResult != null && !currentResult.frames().isEmpty()) {
                if (timelineSlider.getValueIsAdjusting()) {
                    stopPlayback();
                }
                currentFrameIdx = Math.max(0, Math.min(currentResult.frames().size() - 1, timelineSlider.getValue()));
                applyCurrentFrame();
            }
        });

        percentLabel.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        percentLabel.setForeground(ACCENT_BLUE);
        percentLabel.setPreferredSize(new Dimension(44, 20));
        percentLabel.setHorizontalAlignment(SwingConstants.RIGHT);

        sliderRow.add(tlTitle, BorderLayout.WEST);
        sliderRow.add(timelineSlider, BorderLayout.CENTER);
        sliderRow.add(percentLabel, BorderLayout.EAST);

        JPanel controlsRow = new JPanel(new BorderLayout(12, 0));
        controlsRow.setOpaque(false);

        JPanel leftControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftControls.setOpaque(false);

        playBtn.setPreferredSize(new Dimension(96, 32));
        playBtn.addActionListener(e -> {
            if (isPlaying) stopPlayback();
            else startPlayback();
        });

        resetBtn.setPreferredSize(new Dimension(86, 32));
        resetBtn.addActionListener(e -> {
            stopPlayback();
            currentFrameIdx = 0;
            applyCurrentFrame();
        });

        styleCombo(speedCombo, 108);
        speedCombo.addActionListener(e -> updateTimerInterval());

        JButton camIsoBtn = createStyledButton("3D 기본시점", new Color(0x2b, 0x33, 0x40), TEXT_LIGHT, 11, false);
        camIsoBtn.setPreferredSize(new Dimension(86, 28));
        camIsoBtn.addActionListener(e -> {
            viewer3D.applyCameraPreset(0);
            canvas2D.fitViewToDoor();
        });

        JButton camEyeBtn = createStyledButton("3D 문정면", new Color(0x2b, 0x33, 0x40), TEXT_LIGHT, 11, false);
        camEyeBtn.setPreferredSize(new Dimension(78, 28));
        camEyeBtn.addActionListener(e -> viewer3D.applyCameraPreset(2));

        styleCheckBox(xrayWallsCheck);
        xrayWallsCheck.addActionListener(e -> viewer3D.setXrayWalls(xrayWallsCheck.isSelected()));

        styleCheckBox(showMoversCheck);
        showMoversCheck.addActionListener(e -> {
            viewer3D.setShowMovers(showMoversCheck.isSelected());
            canvas2D.repaint();
        });

        leftControls.add(playBtn);
        leftControls.add(resetBtn);
        leftControls.add(speedCombo);
        leftControls.add(Box.createHorizontalStrut(4));
        leftControls.add(camIsoBtn);
        leftControls.add(camEyeBtn);
        leftControls.add(xrayWallsCheck);
        leftControls.add(showMoversCheck);

        livePhaseLabel.setFont(new Font("Malgun Gothic", Font.BOLD, 13));
        livePhaseLabel.setForeground(TEXT_LIGHT);
        livePhaseLabel.setHorizontalAlignment(SwingConstants.CENTER);

        JButton closeBtn = createStyledButton("닫기", new Color(0x38, 0x42, 0x50), TEXT_LIGHT, 12, false);
        closeBtn.setPreferredSize(new Dimension(86, 32));
        closeBtn.addActionListener(e -> {
            stopPlayback();
            if (embedded) {
                if (onBackToEditor != null) onBackToEditor.run();
            } else {
                dispose();
            }
        });

        controlsRow.add(leftControls, BorderLayout.WEST);
        controlsRow.add(livePhaseLabel, BorderLayout.CENTER);
        controlsRow.add(closeBtn, BorderLayout.EAST);

        bar.add(sliderRow, BorderLayout.NORTH);
        bar.add(controlsRow, BorderLayout.SOUTH);
        return bar;
    }

    private void applyViewLayout(ViewLayout layout) {
        this.currentLayout = layout;
        viewportHost.removeAll();
        switch (layout) {
            case SPLIT -> {
                splitPane.setLeftComponent(canvas2D);
                splitPane.setRightComponent(viewer3D);
                viewportHost.add(splitPane, BorderLayout.CENTER);
                SwingUtilities.invokeLater(() -> splitPane.setDividerLocation(0.50));
            }
            case ONLY_2D -> viewportHost.add(canvas2D, BorderLayout.CENTER);
            case ONLY_3D -> viewportHost.add(viewer3D, BorderLayout.CENTER);
        }
        viewportHost.revalidate();
        viewportHost.repaint();
        SwingUtilities.invokeLater(canvas2D::fitViewToDoor);
    }

    public void recomputeSimulation(boolean resetCamera, boolean autoRestart) {
        stopPlayback();
        Furniture furn = getSelectedFurniture();
        Opening door = getSelectedDoor();
        PostureMode pMode = (PostureMode) postureCombo.getSelectedItem();
        CorridorPreset corridor = (CorridorPreset) corridorCombo.getSelectedItem();

        currentResult = planner.planPassage(plan, furn, door, pMode, corridor,
                includeOtherFurnCheck.isSelected(), reverseDirection);

        int frameCount = currentResult.frames().size();
        suppressSliderEvent = true;
        timelineSlider.setMaximum(Math.max(1, frameCount - 1));
        timelineSlider.setValue(0);
        suppressSliderEvent = false;

        currentFrameIdx = 0;
        viewer3D.loadSimulation(plan, furn, door, currentResult, includeOtherFurnCheck.isSelected(), resetCamera);
        if (resetCamera) {
            canvas2D.fitViewToDoor();
        }
        applyCurrentFrame();

        if (autoRestart && isShowing()) {
            startPlayback();
        }
    }

    private void applyCurrentFrame() {
        if (currentResult == null || currentResult.frames().isEmpty()) return;
        currentFrameIdx = Math.max(0, Math.min(currentResult.frames().size() - 1, currentFrameIdx));
        SimFrame frame = currentResult.frames().get(currentFrameIdx);

        suppressSliderEvent = true;
        timelineSlider.setValue(currentFrameIdx);
        suppressSliderEvent = false;

        int pct = (int) Math.round(frame.progress() * 100.0);
        percentLabel.setText(pct + "%");

        livePhaseLabel.setText(frame.phaseText());
        if (frame.blockedHere()) {
            livePhaseLabel.setForeground(COLOR_FAIL);
        } else if (currentResult.passed() && frame.progress() >= 0.96) {
            boolean narrowWarn = currentResult.minClearanceOverallMm() < com.roomplanner.service.DoorPassageChecker.NARROW_MARGIN_MM * 0.5;
            livePhaseLabel.setForeground(narrowWarn ? COLOR_WARN : COLOR_PASS);
        } else if (frame.minClearanceMm() < 60.0) {
            livePhaseLabel.setForeground(COLOR_WARN);
        } else {
            livePhaseLabel.setForeground(TEXT_LIGHT);
        }

        canvas2D.repaint();
        viewer3D.updateFrame(frame, currentResult.posture());
    }

    private void setupAnimationTimer() {
        animTimer = new Timer(26, e -> {
            if (currentResult == null || currentResult.frames().isEmpty()) {
                stopPlayback();
                return;
            }
            int step = (speedCombo.getSelectedIndex() == 2) ? 2 : 1;
            if (currentFrameIdx < currentResult.frames().size() - 1) {
                currentFrameIdx = Math.min(currentResult.frames().size() - 1, currentFrameIdx + step);
                applyCurrentFrame();
            } else {
                stopPlayback();
            }
        });
    }

    private void updateTimerInterval() {
        if (animTimer == null) return;
        int idx = speedCombo.getSelectedIndex();
        animTimer.setDelay(idx == 0 ? 44 : (idx == 2 ? 22 : 26));
    }

    public void startPlayback() {
        if (currentResult == null || currentResult.frames().isEmpty()) return;
        if (currentFrameIdx >= currentResult.frames().size() - 1) {
            currentFrameIdx = 0;
        }
        isPlaying = true;
        playBtn.setText("■ 일시정지");
        updateTimerInterval();
        animTimer.start();
    }

    public void stopPlayback() {
        isPlaying = false;
        if (animTimer != null) animTimer.stop();
        playBtn.setText("▶ 재생");
    }

    // 테스트 및 외부 제어용 API
    public void setAutoPlayOnOpen(boolean autoPlay) {
        this.autoPlayOnOpen = autoPlay;
    }

    public void setProgressFraction(double fraction) {
        stopPlayback();
        if (currentResult == null || currentResult.frames().isEmpty()) return;
        int idx = (int) Math.round(Math.max(0.0, Math.min(1.0, fraction)) * (currentResult.frames().size() - 1));
        currentFrameIdx = idx;
        applyCurrentFrame();
    }

    public void setCorridorPreset(CorridorPreset preset) {
        corridorCombo.setSelectedItem(preset);
    }

    public void setPostureMode(PostureMode mode) {
        postureCombo.setSelectedItem(mode);
    }

    public SimulationResult getCurrentResult() {
        return currentResult;
    }

    public Passage3DViewer getViewer3D() {
        return viewer3D;
    }

    public JComponent getCanvas2D() {
        return canvas2D;
    }

    private Furniture getSelectedFurniture() {
        int idx = furnitureCombo.getSelectedIndex();
        return (idx >= 0 && idx < furnitures.size()) ? furnitures.get(idx) : furnitures.get(0);
    }

    private Opening getSelectedDoor() {
        int idx = doorCombo.getSelectedIndex();
        return (idx >= 0 && idx < doors.size()) ? doors.get(idx) : doors.get(0);
    }

    // ----------------------------------------------------------------------
    // 2D CAD 모션 시뮬레이션 캔버스 (포락선 + 최소 간격 레이저 + 충돌점 마커 + HUD)
    // ----------------------------------------------------------------------

    private final class Simulation2DCanvas extends JPanel {
        private double scale = 0.13;
        private double panWorldX = 2500;
        private double panWorldY = 2500;
        private int dragStartX, dragStartY;
        private double dragStartPanX, dragStartPanY;

        Simulation2DCanvas() {
            setBackground(CANVAS_BG);
            setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, BORDER_COLOR));

            MouseAdapter ma = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    dragStartX = e.getX();
                    dragStartY = e.getY();
                    dragStartPanX = panWorldX;
                    dragStartPanY = panWorldY;
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    double dx = (e.getX() - dragStartX) / scale;
                    double dy = (e.getY() - dragStartY) / scale;
                    panWorldX = dragStartPanX - dx;
                    panWorldY = dragStartPanY - dy;
                    repaint();
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
            addMouseWheelListener(e -> {
                double factor = Math.exp(-e.getPreciseWheelRotation() * 0.12);
                scale = Math.max(0.03, Math.min(0.65, scale * factor));
                repaint();
            });
        }

        void fitViewToDoor() {
            if (currentResult == null) return;
            Point2D dc = currentResult.doorCenter();
            panWorldX = dc.x();
            panWorldY = dc.y();

            double maxSpan = 4800.0;
            for (SimFrame f : currentResult.frames()) {
                maxSpan = Math.max(maxSpan, Math.abs(f.center().x() - dc.x()) * 2.5 + 1400);
                maxSpan = Math.max(maxSpan, Math.abs(f.center().y() - dc.y()) * 2.5 + 1400);
            }
            int w = Math.max(420, getWidth());
            int h = Math.max(380, getHeight());
            scale = Math.max(0.05, Math.min(0.28, Math.min(w, h) / maxSpan));
            repaint();
        }

        private double sx(double wx) { return getWidth() * 0.5 + (wx - panWorldX) * scale; }
        private double sy(double wy) { return getHeight() * 0.5 + (wy - panWorldY) * scale; }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            drawBlueprintGrid(g);
            drawRooms2D(g);

            if (currentResult != null && !currentResult.frames().isEmpty()) {
                drawSweptEnvelope(g);
                drawOtherFurniture2D(g);
                drawWallsAndCorridor2D(g);
                drawDoorwayPortal2D(g);

                SimFrame active = currentResult.frames().get(currentFrameIdx);
                drawActiveFurniture2D(g, active);
                if (showMoversCheck.isSelected()) {
                    drawMovers2D(g, active);
                }
                drawClearanceLaserOrContacts2D(g, active);
                drawHudOverlay2D(g, active);
            } else {
                drawWallsAndCorridor2D(g);
            }

            // 우측 하단 조작 힌트
            g.setFont(new Font("Malgun Gothic", Font.PLAIN, 11));
            g.setColor(TEXT_MUTED);
            String hint = "2D 평면 뷰  |  휠: 확대/축소 · 드래그: 화면 이동";
            int hw = g.getFontMetrics().stringWidth(hint);
            g.drawString(hint, getWidth() - hw - 12, getHeight() - 10);

            g.dispose();
        }

        private void drawBlueprintGrid(Graphics2D g) {
            double stepMm = 500.0;
            double leftW = panWorldX - (getWidth() * 0.5) / scale;
            double rightW = panWorldX + (getWidth() * 0.5) / scale;
            double topW = panWorldY - (getHeight() * 0.5) / scale;
            double botW = panWorldY + (getHeight() * 0.5) / scale;

            g.setStroke(new BasicStroke(1f));
            for (long i = (long) Math.floor(leftW / stepMm); i * stepMm <= rightW; i++) {
                double wx = i * stepMm;
                boolean major = (i % 2 == 0);
                g.setColor(major ? new Color(0x1c, 0x23, 0x30) : new Color(0x13, 0x18, 0x22));
                int x = (int) Math.round(sx(wx));
                g.drawLine(x, 0, x, getHeight());
            }
            for (long i = (long) Math.floor(topW / stepMm); i * stepMm <= botW; i++) {
                double wy = i * stepMm;
                boolean major = (i % 2 == 0);
                g.setColor(major ? new Color(0x1c, 0x23, 0x30) : new Color(0x13, 0x18, 0x22));
                int y = (int) Math.round(sy(wy));
                g.drawLine(0, y, getWidth(), y);
            }
        }

        private void drawRooms2D(Graphics2D g) {
            g.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
            for (Room r : plan.getRooms()) {
                Path2D path = toPath(r.getCorners());
                Color base = new Color(r.getFillRgb());
                g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), 26));
                g.fill(path);

                Point2D c = r.centroid();
                g.setColor(new Color(0x6e, 0x7a, 0x8a, 150));
                FontMetrics fm = g.getFontMetrics();
                g.drawString(r.getName(), (int) sx(c.x()) - fm.stringWidth(r.getName()) / 2, (int) sy(c.y()));
            }
        }

        /** 가구가 지나간 이동 포락선(Swept Envelope) 및 예정 궤적 중심선 렌더링 */
        private void drawSweptEnvelope(Graphics2D g) {
            List<SimFrame> frames = currentResult.frames();
            Color sweepFill = currentResult.passed()
                    ? new Color(0x3f, 0xb9, 0x50, 14)
                    : new Color(0xf8, 0x51, 0x49, 13);
            Color sweepGhostEdge = currentResult.passed()
                    ? new Color(0x3f, 0xb9, 0x50, 38)
                    : new Color(0xf8, 0x51, 0x49, 34);

            // 전체 예정 포락선 윤곽 (희미한 가이드)
            g.setStroke(new BasicStroke(1f));
            for (int i = 0; i < frames.size(); i += 6) {
                Path2D poly = toPath(frames.get(i).corners());
                g.setColor( new Color(0x58, 0xa6, 0xff, 16) );
                g.draw(poly);
            }

            // 현재 프레임까지 실제로 휩쓸고 지나온 포락선(Swept Volume)
            for (int i = 0; i <= currentFrameIdx; i += 2) {
                Path2D poly = toPath(frames.get(i).corners());
                g.setColor(sweepFill);
                g.fill(poly);
                if (i % 8 == 0) {
                    g.setColor(sweepGhostEdge);
                    g.draw(poly);
                }
            }

            // 중심 궤적 곡선
            Path2D centerCurve = new Path2D.Double();
            for (int i = 0; i < frames.size(); i++) {
                Point2D p = frames.get(i).center();
                if (i == 0) centerCurve.moveTo(sx(p.x()), sy(p.y()));
                else centerCurve.lineTo(sx(p.x()), sy(p.y()));
            }
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10f, new float[]{6f, 5f}, 0f));
            g.setColor(currentResult.passed() ? new Color(0x58, 0xa6, 0xff, 170) : new Color(0xf8, 0x51, 0x49, 170));
            g.draw(centerCurve);

            // 출발점 태그
            Point2D pStart = frames.get(0).center();
            drawPointTag(g, pStart, "출발", new Color(0x58, 0xa6, 0xff));
        }

        private void drawOtherFurniture2D(Graphics2D g) {
            Furniture target = getSelectedFurniture();
            boolean activeObs = includeOtherFurnCheck.isSelected();
            for (Furniture f : plan.getFurniture()) {
                if (f == target) continue;
                Path2D poly = toPath(f.corners());
                if (activeObs) {
                    g.setColor(new Color(0x6e, 0x54, 0x38, 120));
                    g.fill(poly);
                    g.setStroke(new BasicStroke(1.5f));
                    g.setColor(new Color(0xd2, 0x99, 0x22, 200));
                    g.draw(poly);
                } else {
                    g.setColor(new Color(0x48, 0x52, 0x60, 40));
                    g.fill(poly);
                    g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{4f, 4f}, 0f));
                    g.setColor(new Color(0x68, 0x72, 0x80, 80));
                    g.draw(poly);
                }
            }
        }

        private void drawWallsAndCorridor2D(Graphics2D g) {
            Opening selDoor = getSelectedDoor();
            Wall doorWall = selDoor.wall();

            for (Wall w : plan.getWalls()) {
                List<List<Point2D>> solids;
                if (w == doorWall) {
                    solids = new java.util.ArrayList<>();
                    if (selDoor.offset() > 1.0) {
                        solids.add(Geometry.thickLine(w.pointAt(0), w.pointAt(selDoor.offset()), w.thickness()));
                    }
                    if (w.length() - selDoor.endOffset() > 1.0) {
                        solids.add(Geometry.thickLine(w.pointAt(selDoor.endOffset()), w.pointAt(w.length()), w.thickness()));
                    }
                } else {
                    solids = plan.wallSolids(w);
                }

                for (List<Point2D> solid : solids) {
                    Path2D path = toPath(solid);
                    g.setColor(new Color(0x36, 0x3e, 0x4a));
                    g.fill(path);
                    g.setStroke(new BasicStroke(1.5f));
                    g.setColor(new Color(0x95, 0xa2, 0xb3));
                    g.draw(path);
                }
            }

            // 선택적 복도 시뮬레이션 벽체 및 복도 폭 치수선 렌더링
            if (currentResult != null) {
                for (Wall cw : currentResult.extraCorridorWalls()) {
                    List<Point2D> solid = Geometry.thickLine(cw.start(), cw.end(), cw.thickness());
                    Path2D path = toPath(solid);
                    g.setColor(new Color(0x25, 0x3b, 0x52, 220));
                    g.fill(path);
                    g.setStroke(new BasicStroke(1.8f));
                    g.setColor(new Color(0x79, 0xc0, 0xff));
                    g.draw(path);

                    // 복도 유효 폭 치수 화살표 표시
                    CorridorPreset preset = (CorridorPreset) corridorCombo.getSelectedItem();
                    if (preset != null && preset.widthMm > 0) {
                        Point2D dc = currentResult.doorCenter();
                        Point2D in = currentResult.inwardNormal();
                        double ux = in.y(), uy = -in.x();
                        double dimOffsetS = selDoor.width() * 0.5 + 380.0;
                        Point2D a = new Point2D(
                                dc.x() + ux * dimOffsetS - in.x() * (doorWall.thickness() * 0.5),
                                dc.y() + uy * dimOffsetS - in.y() * (doorWall.thickness() * 0.5));
                        Point2D b = new Point2D(
                                a.x() - in.x() * preset.widthMm,
                                a.y() - in.y() * preset.widthMm);
                        drawDimensionCallout(g, a, b, String.format("복도 폭 %.0f cm", preset.widthMm / 10.0),
                                new Color(0x79, 0xc0, 0xff));
                    }
                }
            }
        }

        private void drawDoorwayPortal2D(Graphics2D g) {
            Point2D pL = currentResult.doorLeft();
            Point2D pR = currentResult.doorRight();
            Point2D pC = currentResult.doorCenter();
            Point2D in = currentResult.inwardNormal();

            // 문 개구부 임계 점선
            g.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10f, new float[]{5f, 5f}, 0f));
            g.setColor(new Color(0xf0, 0xa8, 0x30, 190));
            g.draw(new Line2D.Double(sx(pL.x()), sy(pL.y()), sx(pR.x()), sy(pR.y())));

            // 진입 방향 화살표 표시
            double arrowStartDist = -190.0, arrowEndDist = +210.0;
            double ax1 = sx(pC.x() + in.x() * arrowStartDist), ay1 = sy(pC.y() + in.y() * arrowStartDist);
            double ax2 = sx(pC.x() + in.x() * arrowEndDist), ay2 = sy(pC.y() + in.y() * arrowEndDist);
            g.setStroke(new BasicStroke(1.6f));
            g.setColor(new Color(0xf0, 0xa8, 0x30, 130));
            g.draw(new Line2D.Double(ax1, ay1, ax2, ay2));
            drawArrowHead(g, ax1, ay1, ax2, ay2, 7.0);

            // 좌·우 문틀 모서리(Jamb) 강조 포인트
            for (Point2D jamb : new Point2D[]{pL, pR}) {
                double jx = sx(jamb.x()), jy = sy(jamb.y());
                g.setColor(new Color(0xf0, 0xa8, 0x30));
                g.fill(new Ellipse2D.Double(jx - 5.5, jy - 5.5, 11, 11));
                g.setColor(CANVAS_BG);
                g.setStroke(new BasicStroke(1.5f));
                g.draw(new Ellipse2D.Double(jx - 5.5, jy - 5.5, 11, 11));
            }
        }

        private void drawActiveFurniture2D(Graphics2D g, SimFrame frame) {
            Path2D poly = toPath(frame.corners());

            Color fillColor, edgeColor;
            if (frame.blockedHere()) {
                fillColor = new Color(0xf8, 0x51, 0x49, 135);
                edgeColor = new Color(0xff, 0x7b, 0x72);
            } else if (frame.minClearanceMm() < 45.0) {
                fillColor = new Color(0xe3, 0xb3, 0x41, 125);
                edgeColor = new Color(0xf8, 0xd4, 0x66);
            } else {
                fillColor = new Color(0x2f, 0x81, 0xf7, 125);
                edgeColor = new Color(0x79, 0xc0, 0xff);
            }

            g.setColor(fillColor);
            g.fill(poly);

            g.setStroke(new BasicStroke(2.4f));
            g.setColor(edgeColor);
            g.draw(poly);

            // 앞면(0번-1번 꼭짓점) 강조선
            Point2D c0 = frame.corners().get(0);
            Point2D c1 = frame.corners().get(1);
            g.setStroke(new BasicStroke(3.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(Color.WHITE);
            g.draw(new Line2D.Double(sx(c0.x()), sy(c0.y()), sx(c1.x()), sy(c1.y())));

            // 가구 중심 회전 라벨
            double effW = currentResult.posture().effW();
            double effD = currentResult.posture().effD();
            if (Math.min(effW, effD) * scale >= 26) {
                AffineTransform old = g.getTransform();
                g.translate(sx(frame.center().x()), sy(frame.center().y()));
                double rotRad = Math.toRadians(frame.rotationDeg());
                // 글자가 거꾸로 뒤집히지 않도록 가독 각도 보정
                if (Math.cos(rotRad) < 0) rotRad += Math.PI;
                g.rotate(rotRad);

                String label = String.format("%.0f×%.0f cm", effW / 10.0, effD / 10.0);
                g.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
                FontMetrics fm = g.getFontMetrics();
                int tw = fm.stringWidth(label);
                g.setColor(new Color(0x0d, 0x11, 0x17, 175));
                g.fillRoundRect(-tw / 2 - 5, -fm.getHeight() / 2, tw + 10, fm.getHeight(), 6, 6);
                g.setColor(Color.WHITE);
                g.drawString(label, -tw / 2, fm.getAscent() - fm.getHeight() / 2);
                g.setTransform(old);
            }
        }

        private void drawMovers2D(Graphics2D g, SimFrame frame) {
            List<Passage3DViewer.MoverPose> poses = Passage3DViewer.computeMoverPoses(currentResult, frame);
            for (Passage3DViewer.MoverPose mp : poses) {
                Color shirt = mp.isLead() ? new Color(0x2f, 0x81, 0xf7, 225) : new Color(0x2e, 0xa0, 0x43, 225);
                Color helmet = mp.isLead() ? new Color(0xf0, 0xb4, 0x29) : new Color(0x58, 0xa6, 0xff);
                Color skin = new Color(0xf2, 0xc5, 0xa0);

                // 사람 기준 정면(fx, fy)과 우측(rx, ry) 단위 벡터
                double fx = mp.faceDir().x(), fy = mp.faceDir().y();
                double rx = -fy, ry = fx;
                Point2D bc = mp.bodyCenter();

                // 1) 어깨에서 가구 끝면 파지점까지 뻗은 양팔 + 손
                Point2D leftShoulder = new Point2D(bc.x() - rx * 165 + fx * 25, bc.y() - ry * 165 + fy * 25);
                Point2D rightShoulder = new Point2D(bc.x() + rx * 165 + fx * 25, bc.y() + ry * 165 + fy * 25);

                float armStrokePx = (float) Math.max(3.0, 68.0 * scale);
                g.setStroke(new BasicStroke(armStrokePx, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(shirt);
                g.draw(new Line2D.Double(sx(leftShoulder.x()), sy(leftShoulder.y()),
                        sx(mp.leftHand().x()), sy(mp.leftHand().y())));
                g.draw(new Line2D.Double(sx(rightShoulder.x()), sy(rightShoulder.y()),
                        sx(mp.rightHand().x()), sy(mp.rightHand().y())));

                double handR = Math.max(2.8, 42.0 * scale);
                g.setColor(skin);
                g.fill(new Ellipse2D.Double(sx(mp.leftHand().x()) - handR, sy(mp.leftHand().y()) - handR, handR * 2, handR * 2));
                g.fill(new Ellipse2D.Double(sx(mp.rightHand().x()) - handR, sy(mp.rightHand().y()) - handR, handR * 2, handR * 2));

                // 2) 회전된 어깨/몸통 (위에서 내려다본 둥근 타원형 어깨, 폭 380mm × 두께 200mm)
                AffineTransform old = g.getTransform();
                g.translate(sx(bc.x()), sy(bc.y()));
                g.rotate(Math.atan2(fy, fx));

                double torsoD = Math.max(10.0, 200.0 * scale);
                double torsoW = Math.max(18.0, 380.0 * scale);
                Shape torsoShape = new RoundRectangle2D.Double(-torsoD * 0.5, -torsoW * 0.5, torsoD, torsoW, torsoD, torsoD);
                g.setColor(shirt);
                g.fill(torsoShape);
                g.setStroke(new BasicStroke(1.4f));
                g.setColor(new Color(0xe6, 0xed, 0xf3, 210));
                g.draw(torsoShape);

                // 3) 안전모 챙(+X 정면 방향) + 머리 원(지름 205mm)
                double headR = Math.max(5.0, 102.0 * scale);
                g.setColor(helmet);
                g.fill(new RoundRectangle2D.Double(0, -headR * 0.72, headR * 1.28, headR * 1.44, headR * 0.6, headR * 0.6));
                Ellipse2D headCircle = new Ellipse2D.Double(-headR, -headR, headR * 2, headR * 2);
                g.fill(headCircle);
                g.setColor(new Color(0x0d, 0x11, 0x17, 200));
                g.setStroke(new BasicStroke(1.3f));
                g.draw(headCircle);
                g.setTransform(old);
            }
        }

        private void drawClearanceLaserOrContacts2D(Graphics2D g, SimFrame frame) {
            if (frame.blockedHere()) {
                // 물리적 충돌 정지 지점에 붉은 동심원 타겟 마커 표시
                for (Point2D cp : frame.contactPoints()) {
                    double cx = sx(cp.x()), cy = sy(cp.y());
                    g.setColor(new Color(0xff, 0x3b, 0x30, 85));
                    g.fill(new Ellipse2D.Double(cx - 16, cy - 16, 32, 32));
                    g.setStroke(new BasicStroke(2.2f));
                    g.setColor(new Color(0xff, 0x55, 0x4d));
                    g.draw(new Ellipse2D.Double(cx - 12, cy - 12, 24, 24));
                    g.setColor(Color.WHITE);
                    g.fill(new Ellipse2D.Double(cx - 4, cy - 4, 8, 8));
                }
                Point2D badgePos = !frame.contactPoints().isEmpty()
                        ? frame.contactPoints().get(0)
                        : currentResult.doorCenter();
                String tag = frame.heightBlocked() ? "상단 문틀 높이 걸림!" : "문틀/벽 물리 접촉 정지!";
                drawFloatingPill(g, sx(badgePos.x()), sy(badgePos.y()) - 22, tag,
                        new Color(0x6e, 0x18, 0x18), new Color(0xff, 0xb4, 0xae), COLOR_FAIL);
            } else if (frame.clearanceOnFurniture() != null && frame.clearanceOnObstacle() != null
                    && frame.minClearanceMm() < 1100.0) {
                // 실시간 최소 여유 간격 레이저 측정선
                double x1 = sx(frame.clearanceOnFurniture().x());
                double y1 = sy(frame.clearanceOnFurniture().y());
                double x2 = sx(frame.clearanceOnObstacle().x());
                double y2 = sy(frame.clearanceOnObstacle().y());

                Color laserColor = (frame.minClearanceMm() < 45.0) ? COLOR_WARN : new Color(0x3f, 0xb9, 0x50);
                g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                        10f, new float[]{4f, 4f}, 0f));
                g.setColor(laserColor);
                g.draw(new Line2D.Double(x1, y1, x2, y2));

                g.fill(new Ellipse2D.Double(x1 - 3.5, y1 - 3.5, 7, 7));
                g.fill(new Ellipse2D.Double(x2 - 3.5, y2 - 3.5, 7, 7));

                String distTxt = String.format("최소 간격 %.1f cm", frame.minClearanceMm() / 10.0);
                drawFloatingPill(g, (x1 + x2) * 0.5, (y1 + y2) * 0.5 - 16, distTxt,
                        new Color(0x13, 0x23, 0x1c, 230), Color.WHITE, laserColor);
            }
        }

        private void drawHudOverlay2D(Graphics2D g, SimFrame frame) {
            int padX = 14, padY = 14;
            int boxW = Math.min(getWidth() - 28, 430);
            int boxH = 104;

            boolean narrowWarn = currentResult.passed()
                    && currentResult.minClearanceOverallMm() < com.roomplanner.service.DoorPassageChecker.NARROW_MARGIN_MM * 0.5;
            g.setColor(new Color(0x16, 0x1c, 0x24, 228));
            g.fill(new RoundRectangle2D.Double(padX, padY, boxW, boxH, 12, 12));
            g.setStroke(new BasicStroke(1.2f));
            g.setColor(!currentResult.passed() ? new Color(0x9e, 0x2a, 0x2b)
                    : narrowWarn ? new Color(0xb5, 0x84, 0x1e) : new Color(0x2e, 0x7d, 0x42));
            g.draw(new RoundRectangle2D.Double(padX, padY, boxW, boxH, 12, 12));

            // 상태 배지 + 헤드라인
            String badge = !currentResult.passed() ? "통과 불가" : narrowWarn ? "여유 좁음" : "통과 가능";
            Color bColor = !currentResult.passed() ? COLOR_FAIL : narrowWarn ? COLOR_WARN : COLOR_PASS;
            g.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
            int bw = g.getFontMetrics().stringWidth(badge) + 14;
            g.setColor(new Color(bColor.getRed(), bColor.getGreen(), bColor.getBlue(), 45));
            g.fillRoundRect(padX + 12, padY + 11, bw, 20, 6, 6);
            g.setColor(bColor);
            g.drawRoundRect(padX + 12, padY + 11, bw, 20, 6, 6);
            g.drawString(badge, padX + 19, padY + 25);

            g.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
            g.setColor(TEXT_LIGHT);
            String head = trimToWidth(g.getFontMetrics(), currentResult.headline(), boxW - bw - 34);
            g.drawString(head, padX + 20 + bw, padY + 25);

            // 적용 자세 정보
            g.setFont(new Font("Malgun Gothic", Font.PLAIN, 11));
            g.setColor(new Color(0xb8, 0xc4, 0xd0));
            String line2 = "적용 자세: " + currentResult.posture().description();
            g.drawString(trimToWidth(g.getFontMetrics(), line2, boxW - 24), padX + 12, padY + 49);

            // 실시간 수치 텔레메트리
            String clearStr = frame.blockedHere() ? "0.0 cm (접촉)" : String.format("%.1f cm", frame.minClearanceMm() / 10.0);
            String line3 = String.format("실시간 최소 간격: %s   |   총 회전 반경: %.0f°   |   탐색: %,d 상태 (%d ms)",
                    clearStr, currentResult.totalRotationSweepDeg(),
                    currentResult.exploredStates(), currentResult.solveTimeMs());
            g.setColor(ACCENT_BLUE);
            g.drawString(trimToWidth(g.getFontMetrics(), line3, boxW - 24), padX + 12, padY + 70);

            // 하단 세부 설명
            g.setColor(TEXT_MUTED);
            g.drawString(trimToWidth(g.getFontMetrics(), currentResult.detailReason(), boxW - 24), padX + 12, padY + 91);
        }

        private void drawDimensionCallout(Graphics2D g, Point2D a, Point2D b, String text, Color color) {
            double x1 = sx(a.x()), y1 = sy(a.y()), x2 = sx(b.x()), y2 = sy(b.y());
            g.setStroke(new BasicStroke(1.4f));
            g.setColor(color);
            g.draw(new Line2D.Double(x1, y1, x2, y2));
            drawArrowHead(g, x2, y2, x1, y1, 6.0);
            drawArrowHead(g, x1, y1, x2, y2, 6.0);
            drawFloatingPill(g, (x1 + x2) * 0.5, (y1 + y2) * 0.5, text,
                    new Color(0x14, 0x22, 0x34, 225), color, color);
        }

        private void drawArrowHead(Graphics2D g, double x1, double y1, double x2, double y2, double size) {
            double ang = Math.atan2(y2 - y1, x2 - x1);
            Path2D head = new Path2D.Double();
            head.moveTo(x2, y2);
            head.lineTo(x2 - size * Math.cos(ang - 0.45), y2 - size * Math.sin(ang - 0.45));
            head.lineTo(x2 - size * Math.cos(ang + 0.45), y2 - size * Math.sin(ang + 0.45));
            head.closePath();
            g.fill(head);
        }

        private void drawPointTag(Graphics2D g, Point2D pt, String label, Color color) {
            double x = sx(pt.x()), y = sy(pt.y());
            g.setColor(color);
            g.fill(new Ellipse2D.Double(x - 4, y - 4, 8, 8));
            drawFloatingPill(g, x, y - 16, label, new Color(0x16, 0x22, 0x32, 220), color, color);
        }

        private void drawFloatingPill(Graphics2D g, double cx, double cy, String text,
                                      Color bg, Color fg, Color border) {
            g.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
            FontMetrics fm = g.getFontMetrics();
            int tw = fm.stringWidth(text);
            int pw = tw + 12, ph = fm.getHeight() + 4;
            int rx = (int) Math.round(cx - pw * 0.5);
            int ry = (int) Math.round(cy - ph * 0.5);

            g.setColor(bg);
            g.fillRoundRect(rx, ry, pw, ph, 8, 8);
            g.setStroke(new BasicStroke(1.1f));
            g.setColor(border);
            g.drawRoundRect(rx, ry, pw, ph, 8, 8);
            g.setColor(fg);
            g.drawString(text, rx + 6, ry + fm.getAscent() + 2);
        }

        private Path2D toPath(List<Point2D> pts) {
            Path2D.Double path = new Path2D.Double();
            for (int i = 0; i < pts.size(); i++) {
                Point2D p = pts.get(i);
                if (i == 0) path.moveTo(sx(p.x()), sy(p.y()));
                else path.lineTo(sx(p.x()), sy(p.y()));
            }
            path.closePath();
            return path;
        }

        private String trimToWidth(FontMetrics fm, String s, int maxPx) {
            if (s == null || fm.stringWidth(s) <= maxPx) return s;
            String ell = "...";
            int len = s.length();
            while (len > 4 && fm.stringWidth(s.substring(0, len) + ell) > maxPx) {
                len--;
            }
            return s.substring(0, len) + ell;
        }
    }

    // ----------------------------------------------------------------------
    // UI 스타일 유틸리티 (Windows L&F 고대비 보장)
    // ----------------------------------------------------------------------

    private static JLabel createFieldLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        l.setForeground(TEXT_LIGHT);
        return l;
    }

    private static void styleCombo(JComboBox<?> combo, int width) {
        combo.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
        combo.setBackground(Color.WHITE);
        combo.setForeground(new Color(0x1f, 0x23, 0x28));
        combo.setPreferredSize(new Dimension(width, 28));
    }

    private static void styleCheckBox(JCheckBox cb) {
        cb.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
        cb.setForeground(TEXT_LIGHT);
        cb.setOpaque(false);
        cb.setFocusPainted(false);
    }

    private static JButton createStyledButton(String text, Color defaultBg, Color fg, int fontSize, boolean bold) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Color activeBg = (Color) getClientProperty("activeBg");
                Color bg = (activeBg != null) ? activeBg : defaultBg;
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (!isEnabled()) {
                    g2.setColor(new Color(55, 60, 70));
                } else if (getModel().isPressed()) {
                    g2.setColor(bg.darker());
                } else if (getModel().isRollover()) {
                    g2.setColor(bg.brighter());
                } else {
                    g2.setColor(bg);
                }
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.setColor(new Color(255, 255, 255, 28));
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        btn.setFont(new Font("Malgun Gothic", bold ? Font.BOLD : Font.PLAIN, fontSize));
        btn.setForeground(fg);
        btn.setContentAreaFilled(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setOpaque(false);
        btn.setMargin(new Insets(4, 10, 4, 10));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return btn;
    }
}
