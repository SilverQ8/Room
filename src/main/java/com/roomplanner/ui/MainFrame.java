package com.roomplanner.ui;

import com.roomplanner.model.*;
import com.roomplanner.service.IkeaShoppingService;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 메인 창: 상단 기능별 리본 탭 + [2D 도면 | 3D 입체] 탭 + 하단 상태줄. */
public class MainFrame extends JFrame {

    // CatalogPanel과 통일한 밝은 테마 색상
    private static final Color RIBBON_HEADER_BG = new Color(0xEC, 0xEF, 0xF3);
    private static final Color RIBBON_BODY_BG = Color.WHITE;
    private static final Color LINE_COLOR = new Color(0xCD, 0xD2, 0xDC);
    private static final Color DIVIDER_COLOR = new Color(0xD8, 0xDE, 0xE4);
    private static final Color ACCENT_COLOR = new Color(0x09, 0x69, 0xDA);
    private static final Color TEXT_COLOR = new Color(0x24, 0x29, 0x2F);
    private static final Color SUB_TEXT_COLOR = new Color(0x57, 0x60, 0x6A);
    private static final Color HINT_TEXT_COLOR = new Color(0x6E, 0x77, 0x81);
    private static final Color BTN_BG = new Color(0xF6, 0xF8, 0xFA);
    private static final Color BTN_HOVER = new Color(0xE8, 0xF1, 0xFB);
    private static final Color BTN_PRESSED = new Color(0xD4, 0xE5, 0xF9);
    private static final Color BTN_BORDER = new Color(0xD0, 0xD7, 0xDE);

    private final PlanEditor editor = new PlanEditor();
    private final Viewer3D viewer = new Viewer3D();
    private final JTabbedPane tabs = new JTabbedPane();
    private final CatalogPanel catalog = new CatalogPanel(this::onCatalogPick);
    private final JLabel statusLabel = new JLabel(" ");
    private final Map<PlanEditor.Tool, JToggleButton> toolButtons = new EnumMap<>(PlanEditor.Tool.class);
    private final List<RibbonTabButton> ribbonTabButtons = new ArrayList<>();
    private final CardLayout ribbonCards = new CardLayout();
    private final JPanel ribbonBody = new JPanel(ribbonCards);
    private final IkeaShoppingService shoppingService = new IkeaShoppingService();
    private JSpinner thicknessSpinner;
    private JSpinner heightSpinner;
    private boolean syncingSpinners;

    public MainFrame() {
        super("Room Planner — 2D 설계 → 3D 입체");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1280, 800);
        setLocationRelativeTo(null);

        tabs.addTab("2D 도면", editor);
        tabs.addTab("3D 입체", viewer);
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedComponent() == viewer) {
                viewer.rebuild(editor.getPlan());
                statusLabel.setText("3D:  왼쪽 드래그 = 회전   ·   오른쪽 드래그 = 이동   ·   휠 = 확대/축소   ·   빨간 상자 = 겹친 가구");
            } else {
                editor.requestFocusInWindow();
            }
        });

        editor.setStatusListener(s -> {
            if (tabs.getSelectedComponent() == editor) statusLabel.setText(s);
        });
        editor.setToolListener(t -> {
            toolButtons.get(t).setSelected(true);
            catalog.setActive(t == PlanEditor.Tool.FURNITURE ? editor.getFurnitureType() : null);   // 배치 중인 종류 강조
        });
        editor.setSelectionListener(sel -> {
            if (sel instanceof com.roomplanner.model.Wall w && thicknessSpinner != null && heightSpinner != null) {
                syncingSpinners = true;
                thicknessSpinner.setValue((int) Math.round(w.thickness()));
                heightSpinner.setValue((int) Math.round(w.height()));
                syncingSpinners = false;
            }
        });

        statusLabel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        add(buildRibbon(), BorderLayout.NORTH);
        add(catalog, BorderLayout.WEST);
        add(tabs, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);

        editor.setAssemblyHandler(this::editSelectedFurniture);

        toolButtons.get(PlanEditor.Tool.SELECT).setSelected(true);
        selectRibbonTab(1);   // 시작할 때는 '설계 도구' 탭을 바로 보여 준다
        editor.setPlan(SamplePlan.create());   // 처음엔 예제를 보여 준다
    }

    /** 카탈로그 카드를 눌렀을 때: 기본은 화면 중앙에 바로 추가, Shift면 마우스로 위치 지정 모드. */
    private void onCatalogPick(Furniture.Type type, boolean placeWithMouse) {
        tabs.setSelectedIndex(0);
        if (placeWithMouse) editor.setFurnitureType(type);
        else editor.addFurnitureAtCenter(type);
        editor.requestFocusInWindow();   // 이어서 R(회전), Delete 같은 키가 바로 먹도록
    }

    public CatalogPanel getCatalog() { return catalog; }
    public PlanEditor getEditor() { return editor; }
    public Viewer3D getViewer() { return viewer; }
    public void selectTab(int index) { tabs.setSelectedIndex(index); }
    public int getRibbonTabCount() { return ribbonTabButtons.size(); }

    public void selectRibbonTab(int index) {
        if (index < 0 || index >= ribbonTabButtons.size()) return;
        for (int i = 0; i < ribbonTabButtons.size(); i++) {
            ribbonTabButtons.get(i).setSelected(i == index);
        }
        ribbonCards.show(ribbonBody, ribbonTabButtons.get(index).cardKey);
        ribbonBody.revalidate();
        ribbonBody.repaint();
        if (ribbonBody.getParent() != null) ribbonBody.getParent().repaint();
    }

    // ------------------------------------------------------------------
    // 상단 기능별 리본 탭 구성
    // ------------------------------------------------------------------

    private JPanel buildRibbon() {
        JPanel tabsStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        tabsStrip.setOpaque(false);
        tabsStrip.setBorder(BorderFactory.createEmptyBorder(6, 10, 0, 10));

        addRibbonTab(tabsStrip, "FILE", "파일", buildFileTab());
        addRibbonTab(tabsStrip, "DESIGN", "설계 도구", buildDesignTab());
        addRibbonTab(tabsStrip, "EDIT", "편집 · 화면", buildEditViewTab());
        addRibbonTab(tabsStrip, "IMPORT", "평면도 · 면적", buildFloorplanAreaTab());
        addRibbonTab(tabsStrip, "FURNITURE", "가구 제작 · 추천", buildFurnitureTab());

        // '문 통과 검사'는 클릭 즉시 판정표·시뮬레이션 토글이 들어 있는 통합 창을 띄운다
        JButton passageTabBtn = createPassageLaunchButton("문 통과 검사",
                "문 통과 판정표와 2D·3D 반입 시뮬레이션을 한 창에서 토글하며 확인합니다",
                this::openDoorPassageCheckDialog);
        tabsStrip.add(passageTabBtn);

        // 어떤 탭에 있든 자주 쓰는 실행 취소·전체 보기는 우측 상단에 고정
        JPanel quickStrip = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        quickStrip.setOpaque(false);
        quickStrip.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 12));
        JButton undoBtn = createRibbonButton("실행 취소", null, "마지막 작업을 되돌립니다 (Ctrl+Z)", editor::undo);
        JButton zoomBtn = createRibbonButton("전체 보기", null, "도면 전체가 화면에 들어오도록 맞춥니다 (Home)", editor::zoomExtents);
        quickStrip.add(undoBtn);
        quickStrip.add(zoomBtn);

        JPanel header = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                g.setColor(LINE_COLOR);
                int y = getHeight() - 1;
                RibbonTabButton active = ribbonTabButtons.stream().filter(AbstractButton::isSelected).findFirst().orElse(null);
                if (active != null && active.getParent() != null) {
                    Point p = SwingUtilities.convertPoint(active.getParent(), active.getLocation(), this);
                    g.drawLine(0, y, p.x, y);
                    g.drawLine(p.x + active.getWidth() - 1, y, getWidth(), y);
                } else {
                    g.drawLine(0, y, getWidth(), y);
                }
            }
        };
        header.setBackground(RIBBON_HEADER_BG);
        header.add(tabsStrip, BorderLayout.WEST);
        header.add(quickStrip, BorderLayout.EAST);

        ribbonBody.setBackground(RIBBON_BODY_BG);
        ribbonBody.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, LINE_COLOR));

        JPanel container = new JPanel(new BorderLayout());
        container.add(header, BorderLayout.NORTH);
        container.add(ribbonBody, BorderLayout.CENTER);
        return container;
    }

    private void addRibbonTab(JPanel strip, String key, String title, JToolBar bar) {
        int idx = ribbonTabButtons.size();
        RibbonTabButton tabBtn = new RibbonTabButton(title, key);
        tabBtn.addActionListener(e -> selectRibbonTab(idx));
        ribbonTabButtons.add(tabBtn);
        strip.add(tabBtn);
        ribbonBody.add(bar, key);
    }

    /** [파일] 탭: 새로 만들기, 예제, 저장, 불러오기. */
    private JToolBar buildFileTab() {
        JToolBar bar = newRibbonBar();
        addSectionLabel(bar, "도면 시작");
        addButton(bar, "새로 만들기", "빈 도면에서 새로 설계를 시작합니다", () -> {
            editor.clearBackgroundTrace();
            editor.setPlan(new Plan());
            tabs.setSelectedIndex(0);
        });
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "예제", "기본 예제 도면(거실·침실·가구)을 불러옵니다", () -> {
            editor.clearBackgroundTrace();
            editor.setPlan(SamplePlan.create());
            tabs.setSelectedIndex(0);
        });

        addSectionDivider(bar);
        addSectionLabel(bar, "저장소");
        addButton(bar, "저장", "현재 도면을 .rplan 파일로 저장합니다", this::save);
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "불러오기", "저장해 둔 .rplan 도면 파일을 불러옵니다", () -> {
            editor.clearBackgroundTrace();
            load();
        });

        addHintLabel(bar, "설계한 도면을 파일(.rplan)로 보관하거나 예제 도면으로 빠르게 시작할 수 있습니다");
        return bar;
    }

    /** [설계 도구] 탭: 그리기/선택 도구, 벽 두께·높이. */
    private JToolBar buildDesignTab() {
        JToolBar bar = newRibbonBar();
        addSectionLabel(bar, "도구");

        ButtonGroup group = new ButtonGroup();
        PlanEditor.Tool[] tools = PlanEditor.Tool.values();
        for (int i = 0; i < tools.length; i++) {
            PlanEditor.Tool t = tools[i];
            JToggleButton b = createRibbonToggle(t.label + " (" + t.key + ")");
            b.addActionListener(e -> {
                tabs.setSelectedIndex(0);
                editor.setTool(t);
            });
            group.add(b);
            bar.add(b);
            if (i < tools.length - 1) bar.add(Box.createHorizontalStrut(5));
            toolButtons.put(t, b);
        }

        addSectionDivider(bar);
        addSectionLabel(bar, "벽 치수");

        JLabel thickLabel = new JLabel("두께(mm) ");
        thickLabel.setForeground(TEXT_COLOR);
        bar.add(thickLabel);
        thicknessSpinner = new JSpinner(new SpinnerNumberModel(150, 50, 600, 10));
        thicknessSpinner.addChangeListener(e -> {
            if (!syncingSpinners) editor.setWallThickness(((Number) thicknessSpinner.getValue()).doubleValue());
        });
        thicknessSpinner.setMaximumSize(thicknessSpinner.getPreferredSize());
        bar.add(thicknessSpinner);

        bar.add(Box.createHorizontalStrut(10));
        JLabel heightLabel = new JLabel("높이(mm) ");
        heightLabel.setForeground(TEXT_COLOR);
        bar.add(heightLabel);
        heightSpinner = new JSpinner(new SpinnerNumberModel(2400, 1000, 5000, 100));
        heightSpinner.addChangeListener(e -> {
            if (!syncingSpinners) editor.setWallHeight(((Number) heightSpinner.getValue()).doubleValue());
        });
        heightSpinner.setMaximumSize(heightSpinner.getPreferredSize());
        bar.add(heightSpinner);
        return bar;
    }

    /** [편집 · 화면] 탭: 선택 항목 편집 및 3D 표시 옵션. */
    private JToolBar buildEditViewTab() {
        JToolBar bar = newRibbonBar();
        addSectionLabel(bar, "선택 편집");
        addButton(bar, "색상(C)", "선택한 방이나 가구의 색상을 변경합니다 (단축키 C)", editor::recolorSelected);
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "이름(N)", "선택한 방이나 가구의 이름을 변경합니다 (단축키 N)", editor::renameSelected);
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "회전(R)", "선택한 가구를 회전합니다 (단축키 R)", editor::rotateSelected);
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "크기/길이", "선택한 벽·문·창문·가구의 치수를 입력해 변경합니다", editor::resizeSelected);
        bar.add(Box.createHorizontalStrut(5));
        addButton(bar, "삭제(Del)", "선택한 항목을 도면에서 삭제합니다 (Delete)", editor::deleteSelected);

        addSectionDivider(bar);
        addSectionLabel(bar, "3D 보기");
        JCheckBox fade = new JCheckBox("보는 쪽 벽 투명(3D)", true);
        fade.setFocusable(false);
        fade.setOpaque(false);
        fade.setForeground(TEXT_COLOR);
        fade.setToolTipText("3D에서 카메라와 마주 보는 바깥벽을 반투명하게 해서 방 안이 보이게 합니다");
        fade.addActionListener(e -> viewer.setFadeFacingWalls(fade.isSelected()));
        bar.add(fade);
        return bar;
    }

    /** [평면도 · 면적] 탭: 평면도 이미지 자동 인식 및 건축물대장 면적 맞춤. */
    private JToolBar buildFloorplanAreaTab() {
        JToolBar bar = newRibbonBar();
        addSectionLabel(bar, "자동 인식");
        bar.add(featureButton("평면도 이미지 인식", new Color(0x09, 0x69, 0xda),
                "평면도 사진(JPG/PNG)을 불러와 벽·문·창문·방을 자동으로 인식합니다", this::openFloorplanImportDialog));

        addSectionDivider(bar);
        addSectionLabel(bar, "크기 맞춤");
        bar.add(featureButton("건축물대장 면적으로 크기 맞추기", new Color(0xb0, 0x4a, 0x00),
                "건축HUB(공공데이터포털)의 건축면적·층별 면적 또는 직접 입력한 면적에 맞춰 도면 전체를 같은 비율로 키우거나 줄입니다",
                this::openBuildingAreaFitDialog));

        addHintLabel(bar, "이미지에서 도면을 추출한 뒤 실제 건축물대장 면적에 맞춰 치수 비율을 보정합니다");
        return bar;
    }

    /** [가구 제작 · 추천] 탭: 맞춤 가구 조립/만들기 및 IKEA 추천 검색. */
    private JToolBar buildFurnitureTab() {
        JToolBar bar = newRibbonBar();
        addSectionLabel(bar, "맞춤 가구");
        bar.add(featureButton("가구 조립/만들기", new Color(0x6f, 0x42, 0xc1),
                "가구를 선택하고 누르면 그 가구를 조립 화면에서 고치고, 선택이 없으면 새로 만듭니다 (단축키 E)",
                this::openCustomFurnitureDialog));

        addSectionDivider(bar);
        addSectionLabel(bar, "온라인 추천");
        bar.add(featureButton("[IKEA] 가구 추천 검색", new Color(0x09, 0x69, 0xda),
                "방 크기와 용도에 맞는 IKEA 가구를 검색해 도면에 바로 배치합니다", this::openRecommendationDialog));

        addHintLabel(bar, "부품을 조립해 원하는 치수의 가구를 만들거나 실시간 추천 가구를 배치합니다");
        return bar;
    }

    private JButton createPassageLaunchButton(String title, String tooltip, Runnable action) {
        Color green = new Color(0x1a, 0x6b, 0x2c);
        JButton b = new JButton(title) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean pressed = getModel().isPressed();
                boolean hover = getModel().isRollover();
                Shape pill = new RoundRectangle2D.Float(1f, 2f, getWidth() - 2f, getHeight() - 5f, 7f, 7f);
                g.setColor(blend(Color.WHITE, green, pressed ? 0.22f : hover ? 0.14f : 0.06f));
                g.fill(pill);
                g.setColor(blend(Color.WHITE, green, hover || pressed ? 0.55f : 0.30f));
                g.draw(pill);
                g.dispose();
                super.paintComponent(g0);
            }
        };
        b.setFocusable(false);
        b.setContentAreaFilled(false);
        b.setOpaque(false);
        b.setRolloverEnabled(true);
        b.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        b.setForeground(green);
        b.setBorder(BorderFactory.createEmptyBorder(7, 14, 7, 14));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        if (tooltip != null) b.setToolTipText(tooltip);
        b.addActionListener(e -> action.run());
        return b;
    }

    private JToolBar newRibbonBar() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.setOpaque(true);
        bar.setBackground(RIBBON_BODY_BG);
        bar.setBorder(BorderFactory.createEmptyBorder(7, 14, 7, 14));
        return bar;
    }

    private void addSectionLabel(JToolBar bar, String title) {
        JLabel lbl = new JLabel(title) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(0xEC, 0xF0, 0xF4));
                g.fill(new RoundRectangle2D.Float(0, 1, getWidth(), getHeight() - 2, 6f, 6f));
                g.dispose();
                super.paintComponent(g0);
            }
        };
        lbl.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
        lbl.setForeground(SUB_TEXT_COLOR);
        lbl.setBorder(BorderFactory.createEmptyBorder(3, 7, 3, 7));
        bar.add(lbl);
        bar.add(Box.createHorizontalStrut(7));
    }

    private void addSectionDivider(JToolBar bar) {
        bar.add(Box.createHorizontalStrut(12));
        JComponent line = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(DIVIDER_COLOR);
                int x = getWidth() / 2;
                int pad = Math.max(2, (getHeight() - 20) / 2);
                g.drawLine(x, pad, x, getHeight() - pad);
            }
        };
        line.setPreferredSize(new Dimension(1, 24));
        line.setMaximumSize(new Dimension(1, 28));
        bar.add(line);
        bar.add(Box.createHorizontalStrut(12));
    }

    private void addHintLabel(JToolBar bar, String text) {
        bar.add(Box.createHorizontalStrut(14));
        JLabel hint = new JLabel(text);
        hint.setFont(new Font("Malgun Gothic", Font.PLAIN, 11));
        hint.setForeground(HINT_TEXT_COLOR);
        bar.add(hint);
    }

    private JButton featureButton(String text, Color fg, String tooltip, Runnable action) {
        return createRibbonButton(text, fg, tooltip, action);
    }

    /** 문 통과 검사에 필요한 대상. */
    private record DoorCheckTarget(Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                   Furniture furniture, Opening nearestDoor) {}

    /** 문과 가구가 있는지 확인하고, 선택한 가구(없으면 첫 가구)와 그 가구에서 가장 가까운 문을 고른다. 없으면 안내하고 null. */
    private DoorCheckTarget prepareDoorCheck() {
        Plan plan = editor.getPlan();
        List<Opening> doors = plan.getOpenings().stream()
                .filter(o -> o.type() == Opening.Type.DOOR)
                .toList();

        if (doors.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "도면에 문이 없습니다.\n문(D) 도구를 이용해 벽에 문을 먼저 배치해 주세요.",
                    "문 없음", JOptionPane.WARNING_MESSAGE);
            return null;
        }

        List<Furniture> furnitures = plan.getFurniture();
        if (furnitures.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "도면에 배치된 가구가 없습니다.\n카탈로그나 추천 검색을 통해 가구를 먼저 배치해 주세요.",
                    "가구 없음", JOptionPane.WARNING_MESSAGE);
            return null;
        }

        Furniture selectedFurniture = (editor.getSelected() instanceof Furniture f) ? f : furnitures.get(0);
        final Furniture fRef = selectedFurniture;
        Opening nearestDoor = doors.stream().min(Comparator.comparingDouble(d -> {
            Point2D dCenter = d.wall().pointAt(d.offset() + d.width() / 2.0);
            return Math.hypot(dCenter.x() - fRef.getX(), dCenter.y() - fRef.getY());
        })).orElse(doors.get(0));
        return new DoorCheckTarget(plan, furnitures, doors, selectedFurniture, nearestDoor);
    }

    /** 판정표와 2D·3D 반입 시뮬레이션을 한 창 안에서 토글할 수 있는 통합 문 통과 검사 창을 띄운다. */
    public void openDoorPassageDialog(boolean startInSimulation) {
        DoorCheckTarget t = prepareDoorCheck();
        if (t == null) return;
        new DoorPassageDialog(this, t.plan(), t.furnitures(), t.doors(),
                t.furniture(), t.nearestDoor(), startInSimulation).setVisible(true);
    }

    /** 통합 문 통과 검사 창을 시뮬레이션 모드로 연다. */
    public void openPassageSimulationDialog() {
        openDoorPassageDialog(true);
    }

    /** 통합 문 통과 검사 창을 판정표 모드로 연다. */
    public void openDoorPassageCheckDialog() {
        openDoorPassageDialog(false);
    }

    /** 그려 둔 도면을 건축물대장(건축HUB)의 면적에 맞춰 같은 비율로 키우거나 줄이는 창. */
    private void openBuildingAreaFitDialog() {
        tabs.setSelectedIndex(0);
        new BuildingAreaFitDialog(this, editor).setVisible(true);
        editor.requestFocusInWindow();
    }

    /** 기본은 부품 조립 창. 곡선 등 자유로운 모양은 그 창의 "전개도로 그리기(고급)"으로 넘어간다. */
    private void openCustomFurnitureDialog() {
        if (editor.getSelected() instanceof Furniture target) {   // 가구를 선택해 둔 상태면 그 가구에서 바로 시작
            editSelectedFurniture(target);
            return;
        }
        openNewFurnitureDialog();
    }

    /** 선택과 상관없이 항상 새 가구를 만든다 (카탈로그의 "부품으로 가구 만들기"). */
    private void openNewFurnitureDialog() {
        PartsFurnitureDialog dlg = new PartsFurnitureDialog(this, this::placeCustomFurniture, this::openNetFurnitureDialog);
        dlg.setVisible(true);
    }

    /** 도면의 가구를 조립 화면으로 불러와 고친다. 전개도로 그린 가구는 부품 정보가 없어서 상자로 바뀌므로 먼저 확인한다. */
    public void editSelectedFurniture(Furniture target) {
        tabs.setSelectedIndex(0);
        if (target.getCustomShape() != null && target.getParts() == null) {
            int ok = JOptionPane.showConfirmDialog(this,
                    "'" + target.getName() + "'은(는) 전개도로 그린 가구라 부품 정보가 없습니다.\n"
                  + "조립 화면에서는 같은 크기의 상자 하나에서 다시 시작하며, 적용하면 기존 모양이 바뀝니다.\n계속할까요?",
                    "조립으로 고치기", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return;
        }
        new PartsFurnitureDialog(this, target, result -> editor.applyAssembly(target, result)).setVisible(true);
        editor.requestFocusInWindow();
    }

    private void openNetFurnitureDialog() {
        new CustomFurnitureDialog(this, this::placeCustomFurniture).setVisible(true);
    }

    private void placeCustomFurniture(Furniture f) {
        tabs.setSelectedIndex(0);
        editor.addCustomFurnitureAtCenter(f);
        editor.requestFocusInWindow();
    }

    private void openRecommendationDialog() {
        RecommendationDialog dlg = new RecommendationDialog(this, editor.getPlan(), shoppingService, f -> {
            tabs.setSelectedIndex(0);
            editor.addCustomFurnitureAtCenter(f);
            editor.requestFocusInWindow();
        });
        dlg.setVisible(true);
    }

    private void openFloorplanImportDialog() {
        FloorplanImportDialog dlg = new FloorplanImportDialog(this, (plan, bgImg, bgW, bgH, attachBg) -> {
            tabs.setSelectedIndex(0);
            editor.setPlan(plan);
            if (attachBg) {
                editor.setBackgroundTrace(bgImg, bgW, bgH);
            } else {
                editor.clearBackgroundTrace();
            }
            editor.zoomExtents();
            editor.requestFocusInWindow();
        });
        dlg.setVisible(true);
    }

    private void addButton(JToolBar bar, String text, String tooltip, Runnable action) {
        bar.add(createRibbonButton(text, null, tooltip, action));
    }

    private JButton createRibbonButton(String text, Color accent, String tooltip, Runnable action) {
        JButton b = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean pressed = getModel().isPressed();
                boolean hover = getModel().isRollover();
                Color fill;
                Color border;
                if (accent != null) {
                    fill = blend(Color.WHITE, accent, pressed ? 0.22f : hover ? 0.14f : 0.06f);
                    border = blend(Color.WHITE, accent, hover || pressed ? 0.55f : 0.30f);
                } else {
                    fill = pressed ? BTN_PRESSED : hover ? BTN_HOVER : BTN_BG;
                    border = hover || pressed ? new Color(0x8A, 0xB8, 0xF0) : BTN_BORDER;
                }
                Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 7f, 7f);
                g.setColor(fill);
                g.fill(rr);
                g.setColor(border);
                g.draw(rr);
                g.dispose();
                super.paintComponent(g0);
            }
        };
        b.setFocusable(false);
        b.setContentAreaFilled(false);
        b.setOpaque(false);
        b.setRolloverEnabled(true);
        b.setFont(new Font("Malgun Gothic", accent != null ? Font.BOLD : Font.PLAIN, 12));
        b.setForeground(accent != null ? accent : TEXT_COLOR);
        b.setBorder(BorderFactory.createEmptyBorder(5, 11, 5, 11));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        if (tooltip != null) b.setToolTipText(tooltip);
        b.addActionListener(e -> action.run());
        return b;
    }

    private JToggleButton createRibbonToggle(String text) {
        Font plainFont = new Font("Malgun Gothic", Font.PLAIN, 12);
        Font boldFont = new Font("Malgun Gothic", Font.BOLD, 12);
        JToggleButton b = new JToggleButton(text) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                Font cur = getFont();
                int extra = 4;
                if (cur != null && !cur.isBold() && getText() != null) {
                    extra += Math.max(0, getFontMetrics(boldFont).stringWidth(getText())
                            - getFontMetrics(cur).stringWidth(getText()));
                }
                d.width += extra;
                return d;
            }

            @Override
            public Dimension getMaximumSize() {
                return getPreferredSize();
            }

            @Override
            public Dimension getMinimumSize() {
                return getPreferredSize();
            }

            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean sel = isSelected();
                boolean hover = getModel().isRollover();
                boolean pressed = getModel().isPressed();

                Color fill = sel ? BTN_HOVER : (pressed ? BTN_PRESSED : hover ? new Color(0xEE, 0xF4, 0xFC) : BTN_BG);
                Color border = sel ? ACCENT_COLOR : (hover ? new Color(0x8A, 0xB8, 0xF0) : BTN_BORDER);

                Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 7f, 7f);
                g.setColor(fill);
                g.fill(rr);
                g.setColor(border);
                g.setStroke(new BasicStroke(sel ? 1.4f : 1f));
                g.draw(rr);
                g.dispose();
                super.paintComponent(g0);
            }
        };
        b.setFocusable(false);   // 포커스를 도면 캔버스에 남겨 둬야 키보드 입력이 계속 동작한다
        b.setContentAreaFilled(false);
        b.setOpaque(false);
        b.setRolloverEnabled(true);
        b.setBorder(BorderFactory.createEmptyBorder(5, 11, 5, 11));
        b.setFont(plainFont);
        b.setForeground(TEXT_COLOR);
        b.addItemListener(e -> {
            boolean sel = b.isSelected();
            b.setFont(sel ? boldFont : plainFont);
            b.setForeground(sel ? ACCENT_COLOR : TEXT_COLOR);
        });
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }

    private static Color blend(Color base, Color over, float ratio) {
        int r = Math.round(base.getRed() * (1f - ratio) + over.getRed() * ratio);
        int g = Math.round(base.getGreen() * (1f - ratio) + over.getGreen() * ratio);
        int b = Math.round(base.getBlue() * (1f - ratio) + over.getBlue() * ratio);
        return new Color(Math.clamp(r, 0, 255), Math.clamp(g, 0, 255), Math.clamp(b, 0, 255));
    }

    /** 상단 리본 카테고리 탭 버튼 (활성 탭은 아래 흰색 툴바 영역과 자연스럽게 이어진다). */
    private static final class RibbonTabButton extends JToggleButton {
        private static final Font TAB_PLAIN = new Font("Malgun Gothic", Font.PLAIN, 12);
        private static final Font TAB_BOLD = new Font("Malgun Gothic", Font.BOLD, 12);
        private static final Color INACTIVE_FG = new Color(0x3B, 0x43, 0x4B);
        final String cardKey;

        RibbonTabButton(String title, String cardKey) {
            super(title);
            this.cardKey = cardKey;
            setFocusable(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setBorder(BorderFactory.createEmptyBorder(7, 15, 7, 15));
            setFont(TAB_PLAIN);
            setForeground(INACTIVE_FG);
            addItemListener(e -> {
                boolean sel = isSelected();
                setFont(sel ? TAB_BOLD : TAB_PLAIN);
                setForeground(sel ? ACCENT_COLOR : INACTIVE_FG);
            });
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            Font cur = getFont();
            int extra = 4;
            if (cur != null && !cur.isBold() && getText() != null) {
                extra += Math.max(0, getFontMetrics(TAB_BOLD).stringWidth(getText())
                        - getFontMetrics(cur).stringWidth(getText()));
            }
            d.width += extra;
            return d;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            boolean sel = isSelected();
            boolean hover = getModel().isRollover();

            if (sel) {
                float r = 7f;
                Path2D tab = new Path2D.Float();
                tab.moveTo(0.5f, h);
                tab.lineTo(0.5f, r);
                tab.quadTo(0.5f, 0.5f, r, 0.5f);
                tab.lineTo(w - 0.5f - r, 0.5f);
                tab.quadTo(w - 0.5f, 0.5f, w - 0.5f, r);
                tab.lineTo(w - 0.5f, h);

                g.setColor(RIBBON_BODY_BG);
                g.fill(tab);
                g.setColor(LINE_COLOR);
                g.draw(tab);

                // 상단 포인트 바
                g.setColor(ACCENT_COLOR);
                g.fill(new RoundRectangle2D.Float(3f, 1f, w - 6f, 2.5f, 2f, 2f));
            } else if (hover) {
                g.setColor(new Color(0xDF, 0xE5, 0xEE));
                g.fill(new RoundRectangle2D.Float(1f, 2f, w - 2f, h - 5f, 7f, 7f));
            }
            g.dispose();
            super.paintComponent(g0);
        }
    }

    private JFileChooser chooser() {
        JFileChooser fc = new JFileChooser(new File("."));
        fc.setFileFilter(new FileNameExtensionFilter("Room Plan (*.rplan)", "rplan"));
        return fc;
    }

    private void save() {
        JFileChooser fc = chooser();
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase().endsWith(".rplan")) f = new File(f.getPath() + ".rplan");
        try {
            PlanIO.save(editor.getPlan(), Path.of(f.getPath()));
            statusLabel.setText("저장됨: " + f.getAbsolutePath());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "저장 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void load() {
        JFileChooser fc = chooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            editor.setPlan(PlanIO.load(Path.of(fc.getSelectedFile().getPath())));
            tabs.setSelectedIndex(0);
        } catch (IOException | IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, "불러오기 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }
}
