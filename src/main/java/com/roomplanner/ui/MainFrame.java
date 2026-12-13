package com.roomplanner.ui;

import com.roomplanner.model.*;
import com.roomplanner.service.IkeaShoppingService;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 메인 창: 상단 도구 모음(2줄) + [2D 도면 | 3D 입체] 탭 + 하단 상태줄. */
public class MainFrame extends JFrame {

    private final PlanEditor editor = new PlanEditor();
    private final Viewer3D viewer = new Viewer3D();
    private final JTabbedPane tabs = new JTabbedPane();
    private final CatalogPanel catalog = new CatalogPanel(this::onCatalogPick);
    private final JLabel statusLabel = new JLabel(" ");
    private final Map<PlanEditor.Tool, JToggleButton> toolButtons = new EnumMap<>(PlanEditor.Tool.class);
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
        JPanel north = new JPanel(new GridLayout(2, 1));
        north.add(buildToolRow());
        north.add(buildActionRow());
        add(north, BorderLayout.NORTH);
        add(catalog, BorderLayout.WEST);
        add(tabs, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);

        editor.setAssemblyHandler(this::editSelectedFurniture);
        catalog.setOnCustomFurnitureAction(this::openNewFurnitureDialog);
        catalog.setOnRecommendAction(this::openRecommendationDialog);

        toolButtons.get(PlanEditor.Tool.SELECT).setSelected(true);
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

    // ------------------------------------------------------------------

    /** 윗줄: 도구 선택, 가구 종류, 벽 두께/높이. */
    private JToolBar buildToolRow() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);

        ButtonGroup group = new ButtonGroup();
        for (PlanEditor.Tool t : PlanEditor.Tool.values()) {
            JToggleButton b = new JToggleButton(t.label + " (" + t.key + ")");
            b.setFocusable(false);   // 포커스를 도면 캔버스에 남겨 둬야 키보드 입력이 계속 동작한다
            b.addActionListener(e -> {
                tabs.setSelectedIndex(0);
                editor.setTool(t);
            });
            group.add(b);
            bar.add(b);
            toolButtons.put(t, b);
        }

        bar.addSeparator();

        bar.add(new JLabel(" 벽 두께(mm) "));
        thicknessSpinner = new JSpinner(new SpinnerNumberModel(150, 50, 600, 10));
        thicknessSpinner.addChangeListener(e -> {
            if (!syncingSpinners) editor.setWallThickness(((Number) thicknessSpinner.getValue()).doubleValue());
        });
        thicknessSpinner.setMaximumSize(thicknessSpinner.getPreferredSize());
        bar.add(thicknessSpinner);
        bar.add(new JLabel("  벽 높이(mm) "));
        heightSpinner = new JSpinner(new SpinnerNumberModel(2400, 1000, 5000, 100));
        heightSpinner.addChangeListener(e -> {
            if (!syncingSpinners) editor.setWallHeight(((Number) heightSpinner.getValue()).doubleValue());
        });
        heightSpinner.setMaximumSize(heightSpinner.getPreferredSize());
        bar.add(heightSpinner);
        return bar;
    }

    /** 아랫줄: 편집 동작과 파일. */
    private JToolBar buildActionRow() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);

        addButton(bar, "색상(C)", editor::recolorSelected);
        addButton(bar, "이름(N)", editor::renameSelected);
        addButton(bar, "회전(R)", editor::rotateSelected);
        addButton(bar, "크기/길이", editor::resizeSelected);
        addButton(bar, "삭제(Del)", editor::deleteSelected);
        addButton(bar, "실행 취소", editor::undo);
        addButton(bar, "전체 보기", editor::zoomExtents);
        bar.addSeparator();
        addButton(bar, "새로 만들기", () -> {
            editor.clearBackgroundTrace();
            editor.setPlan(new Plan());
            tabs.setSelectedIndex(0);
        });
        addButton(bar, "예제", () -> {
            editor.clearBackgroundTrace();
            editor.setPlan(SamplePlan.create());
            tabs.setSelectedIndex(0);
        });
        addButton(bar, "저장", this::save);
        addButton(bar, "불러오기", () -> {
            editor.clearBackgroundTrace();
            load();
        });
        JButton importFloorplanBtn = new JButton("평면도 이미지 인식");
        importFloorplanBtn.setFocusable(false);
        importFloorplanBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        importFloorplanBtn.setForeground(new Color(0x09, 0x69, 0xda));
        importFloorplanBtn.setToolTipText("평면도 사진(JPG/PNG)을 불러와 자동으로 벽을 인식합니다");
        importFloorplanBtn.addActionListener(e -> openFloorplanImportDialog());
        bar.add(importFloorplanBtn);

        bar.addSeparator();
        JCheckBox fade = new JCheckBox("보는 쪽 벽 투명(3D)", true);
        fade.setFocusable(false);
        fade.setToolTipText("3D에서 카메라와 마주 보는 바깥벽을 반투명하게 해서 방 안이 보이게 합니다");
        fade.addActionListener(e -> viewer.setFadeFacingWalls(fade.isSelected()));
        bar.add(fade);
        bar.addSeparator();
        JButton customBtn = new JButton("가구 조립/만들기");
        customBtn.setToolTipText("가구를 선택하고 누르면 그 가구를 조립 화면에서 고치고, 선택이 없으면 새로 만듭니다 (단축키 E)");
        customBtn.setFocusable(false);
        customBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        customBtn.setForeground(new Color(0x6f, 0x42, 0xc1));
        customBtn.addActionListener(e -> openCustomFurnitureDialog());
        bar.add(customBtn);

        JButton recBtn = new JButton("[IKEA] 가구 추천 검색");
        recBtn.setFocusable(false);
        recBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        recBtn.setForeground(new Color(0x09, 0x69, 0xda));
        recBtn.addActionListener(e -> openRecommendationDialog());
        bar.add(recBtn);

        JButton simBtn = new JButton("[시뮬레이션] 문 통과 반입");
        simBtn.setFocusable(false);
        simBtn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        simBtn.setForeground(new Color(0x1a, 0x6b, 0x2c));
        simBtn.addActionListener(e -> openPassageSimulationDialog());
        bar.add(simBtn);

        return bar;
    }

    public void openPassageSimulationDialog() {
        Plan plan = editor.getPlan();
        List<Opening> doors = plan.getOpenings().stream()
                .filter(o -> o.type() == Opening.Type.DOOR)
                .toList();

        if (doors.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "도면에 문이 없습니다.\n문(D) 도구를 이용해 벽에 문을 먼저 배치해 주세요.",
                    "문 없음", JOptionPane.WARNING_MESSAGE);
            return;
        }

        List<Furniture> furnitures = plan.getFurniture();
        if (furnitures.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "도면에 배치된 가구가 없습니다.\n카탈로그나 추천 검색을 통해 가구를 먼저 배치해 주세요.",
                    "가구 없음", JOptionPane.WARNING_MESSAGE);
            return;
        }

        Furniture selectedFurniture = (editor.getSelected() instanceof Furniture f) ? f : furnitures.get(0);
        final Furniture fRef = selectedFurniture;
        Opening nearestDoor = doors.stream().min(Comparator.comparingDouble(d -> {
            Point2D dCenter = d.wall().pointAt(d.offset() + d.width() / 2.0);
            return Math.hypot(dCenter.x() - fRef.getX(), dCenter.y() - fRef.getY());
        })).orElse(doors.get(0));

        PassageSimulationDialog dlg = new PassageSimulationDialog(this, plan, furnitures, doors, selectedFurniture, nearestDoor);
        dlg.setVisible(true);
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

    private void addButton(JToolBar bar, String text, Runnable action) {
        JButton b = new JButton(text);
        b.setFocusable(false);
        b.addActionListener(e -> action.run());
        bar.add(b);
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
