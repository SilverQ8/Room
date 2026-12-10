package com.roomplanner.ui;

import com.roomplanner.model.BoxPart;
import com.roomplanner.model.CustomShape;
import com.roomplanner.model.Furniture;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 직육면체 부품(상판, 다리, 등받이 ...)을 쌓아서 가구를 만드는 창.
 * 숫자로 정하거나, 앞모습·윗모습에서 끌어서 옮긴다. 오른쪽 3D 미리보기에 바로 반영된다.
 * 곡선처럼 자유로운 모양이 필요하면 "전개도로 그리기(고급)"으로 넘어간다.
 */
public class PartsFurnitureDialog extends JDialog {

    private static final int MAX_CELLS = 32;     // 복셀 해상도 (전개도 방식은 20)
    private static final double SNAP_MM = 10;    // 끌어서 옮길 때 붙는 간격
    private static final int[] SWATCHES = {0x8B5A2B, 0x5C4033, 0x4A90E2, 0x5C6BC0, 0xD9534F, 0x4CAF50, 0x37474F, 0xD8D2C5};

    private final Consumer<Furniture> onCreate;
    private final Runnable onAdvanced;
    private final Furniture editing;     // null이면 새로 만들기, 아니면 이 가구를 고치는 중

    private final List<BoxPart> parts = new ArrayList<>();
    private final DefaultListModel<BoxPart> listModel = new DefaultListModel<>();
    private final JList<BoxPart> partList = new JList<>(listModel);

    private final JTextField furnitureName = new JTextField("내 가구", 14);
    private final JTextField partName = new JTextField(12);
    private final JSpinner xSpin = posSpinner(), ySpin = posSpinner(), zSpin = posSpinner();
    private final JSpinner wSpin = sizeSpinner(), dSpin = sizeSpinner(), hSpin = sizeSpinner();
    private final JButton colorBtn = new JButton("  ");

    private final OrthoView frontView = new OrthoView(true);
    private final OrthoView topView = new OrthoView(false);
    private final CustomFurnitureDialog.VoxelPreview3D preview = new CustomFurnitureDialog.VoxelPreview3D();
    private final JLabel status = new JLabel(" ");
    private final JButton createBtn = new JButton("도면에 가구 바로 생성");

    private boolean syncing;            // 칸을 코드로 바꾸는 동안 변경 이벤트를 무시
    private CustomShape currentShape;

    /**
     * @param onCreate   "생성"을 눌렀을 때 만들어진 가구를 받는다
     * @param onAdvanced "전개도로 그리기(고급)"을 눌렀을 때 실행 (이 창은 먼저 닫힌다)
     */
    public PartsFurnitureDialog(JFrame parent, Consumer<Furniture> onCreate, Runnable onAdvanced) {
        this(parent, null, onCreate, onAdvanced);
    }

    /**
     * 이미 도면에 있는 가구를 조립 화면으로 불러와 고친다.
     * 조립한 적이 있으면 그 부품들을, 처음이면 가구 크기의 상자 하나를 출발점으로 삼는다.
     * @param onApply "변경 적용"을 눌렀을 때 새로 만들어진 가구(이름·크기·색·형상·부품)를 받는다
     */
    public PartsFurnitureDialog(JFrame parent, Furniture existing, Consumer<Furniture> onApply) {
        this(parent, existing, onApply, null);
    }

    private PartsFurnitureDialog(JFrame parent, Furniture existing, Consumer<Furniture> onCreate, Runnable onAdvanced) {
        super(parent, existing == null ? "부품을 조립해서 가구 만들기" : "가구 조립 편집 - " + existing.getName(), true);
        this.onCreate = onCreate;
        this.onAdvanced = onAdvanced;
        this.editing = existing;

        setSize(1180, 740);
        setMinimumSize(new Dimension(980, 620));
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout());

        add(buildTopBar(), BorderLayout.NORTH);
        add(buildPartListPanel(), BorderLayout.WEST);
        add(buildCenter(), BorderLayout.CENTER);
        add(buildPreviewPanel(), BorderLayout.EAST);
        add(buildBottomBar(), BorderLayout.SOUTH);

        wireEditor();
        if (existing == null) {
            loadPreset("의자");   // 빈 화면으로 시작하면 무엇을 할지 막막하므로 의자 예시로 시작
        } else {
            List<BoxPart> start = existing.getParts();
            if (start == null || start.isEmpty()) {
                start = new ArrayList<>();
                start.add(new BoxPart(existing.getName(), 0, 0, 0,
                        existing.getWidth(), existing.getDepth(), existing.getHeight(), existing.getRgb()));
            }
            parts.addAll(start);
            furnitureName.setText(existing.getName());
            createBtn.setText("변경 적용");
            refillList(0);
            rebuild();
        }
    }

    /** 테스트용: 지금 부품들로 만든 형상. */
    public CustomShape currentShape() { return currentShape; }
    /** 테스트용: 부품 목록 (복사본). */
    public List<BoxPart> partsSnapshot() {
        List<BoxPart> out = new ArrayList<>();
        for (BoxPart p : parts) out.add(p.copy());
        return out;
    }
    /** 테스트용: 예시를 불러와 목록을 교체한다. */
    public void loadPreset(String name) {
        parts.clear();
        parts.addAll(BoxPart.preset(name));
        furnitureName.setText(name);
        refillList(0);
        rebuild();
    }

    // ------------------------------------------------------------------
    // 화면 조립
    // ------------------------------------------------------------------

    private JPanel buildTopBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY));
        bar.add(new JLabel("가구 이름:"));
        bar.add(furnitureName);
        bar.add(Box.createHorizontalStrut(10));
        bar.add(new JLabel("예시로 시작:"));
        for (String name : new String[]{"의자", "책상", "책장", "소파"}) {
            JButton b = new JButton(name);
            b.setFocusable(false);
            b.addActionListener(e -> loadPreset(name));
            bar.add(b);
        }
        bar.add(Box.createHorizontalStrut(10));
        JButton advanced = new JButton("전개도로 그리기 (고급)");
        advanced.setFocusable(false);
        advanced.setToolTipText("곡선처럼 자유로운 모양을 그림으로 만들고 싶을 때");
        advanced.addActionListener(e -> {
            dispose();
            onAdvanced.run();
        });
        advanced.setVisible(editing == null);   // 기존 가구를 고칠 때는 전개도 방식으로 넘어가지 않는다
        bar.add(advanced);
        return bar;
    }

    private JPanel buildPartListPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setBorder(new EmptyBorder(8, 8, 8, 4));
        p.setPreferredSize(new Dimension(230, 0));

        JLabel title = new JLabel("부품 목록");
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        p.add(title, BorderLayout.NORTH);

        partList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        partList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                BoxPart part = (BoxPart) value;
                JLabel l = (JLabel) super.getListCellRendererComponent(list, part.name, index, sel, focus);
                l.setIcon(new ColorIcon(part.rgb));
                return l;
            }
        });
        partList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                loadEditor();
                repaintViews();
            }
        });
        p.add(new JScrollPane(partList), BorderLayout.CENTER);

        JPanel buttons = new JPanel(new GridLayout(3, 2, 4, 4));
        buttons.add(button("부품 추가", this::addPart));
        buttons.add(button("복제", this::duplicatePart));
        JButton mirrorLR = button("좌우 대칭", () -> mirrorPart(true));
        mirrorLR.setToolTipText("선택한 부품을 가구 가운데를 기준으로 좌우로 뒤집어 복사 (다리 만들 때)");
        JButton mirrorFB = button("앞뒤 대칭", () -> mirrorPart(false));
        mirrorFB.setToolTipText("선택한 부품을 가구 가운데를 기준으로 앞뒤로 뒤집어 복사 (다리 만들 때)");
        buttons.add(mirrorLR);
        buttons.add(mirrorFB);
        buttons.add(button("삭제", this::deletePart));
        buttons.add(new JLabel());
        p.add(buttons, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildCenter() {
        JPanel center = new JPanel(new BorderLayout(0, 6));
        center.setBorder(new EmptyBorder(8, 4, 8, 4));

        // 선택한 부품의 값
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createTitledBorder("선택한 부품 (단위 mm)"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 6, 3, 6);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0; form.add(new JLabel("이름"), c);
        c.gridx = 1; c.gridwidth = 3; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        form.add(partName, c);
        c.gridwidth = 1; c.fill = GridBagConstraints.NONE; c.weightx = 0;

        addRow(form, c, 1, "가로 위치 X", xSpin, "가로 크기", wSpin);
        addRow(form, c, 2, "앞뒤 위치 Y", ySpin, "깊이 크기", dSpin);
        addRow(form, c, 3, "바닥에서 높이 Z", zSpin, "높이 크기", hSpin);

        c.gridy = 4; c.gridx = 0; form.add(new JLabel("색"), c);
        c.gridx = 1; c.gridwidth = 3; form.add(buildColorRow(), c);
        c.gridwidth = 1;
        center.add(form, BorderLayout.NORTH);

        // 앞모습 / 윗모습: 부품을 끌어서 옮긴다
        JPanel views = new JPanel(new GridLayout(1, 2, 8, 0));
        views.add(frontView);
        views.add(topView);
        center.add(views, BorderLayout.CENTER);

        JLabel tip = new JLabel("<html>※ 그림에서 부품을 끌면 위치가 바뀌어요. 크기는 위 칸에 숫자로 넣어요."
                + " 다리처럼 같은 부품은 <b>복제</b>나 <b>대칭</b> 버튼이 빨라요.</html>");
        tip.setForeground(Color.GRAY);
        center.add(tip, BorderLayout.SOUTH);
        return center;
    }

    private void addRow(JPanel form, GridBagConstraints c, int row, String l1, JSpinner s1, String l2, JSpinner s2) {
        c.gridy = row;
        c.gridx = 0; form.add(new JLabel(l1), c);
        c.gridx = 1; form.add(s1, c);
        c.gridx = 2; form.add(new JLabel(l2), c);
        c.gridx = 3; form.add(s2, c);
    }

    private JPanel buildColorRow() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        row.setOpaque(false);
        for (int rgb : SWATCHES) {
            JButton sb = new JButton();
            sb.setPreferredSize(new Dimension(20, 20));
            sb.setBackground(new Color(rgb));
            sb.setOpaque(true);
            sb.setBorder(BorderFactory.createLineBorder(Color.LIGHT_GRAY));
            sb.setFocusable(false);
            sb.addActionListener(e -> setSelectedColor(rgb));
            row.add(sb);
        }
        colorBtn.setFocusable(false);
        colorBtn.setText("색상...");
        colorBtn.addActionListener(e -> {
            BoxPart p = selected();
            if (p == null) return;
            Color chosen = JColorChooser.showDialog(this, "부품 색상", new Color(p.rgb));
            if (chosen != null) setSelectedColor(chosen.getRGB() & 0xFFFFFF);
        });
        row.add(colorBtn);
        return row;
    }

    private JPanel buildPreviewPanel() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBorder(BorderFactory.createCompoundBorder(
                new EmptyBorder(8, 4, 8, 8), BorderFactory.createLineBorder(Color.LIGHT_GRAY)));
        p.setPreferredSize(new Dimension(380, 0));
        JLabel title = new JLabel("  3D 미리보기 (드래그: 회전)");
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setBorder(new EmptyBorder(8, 6, 8, 6));
        p.add(title, BorderLayout.NORTH);
        p.add(preview, BorderLayout.CENTER);
        return p;
    }

    private JPanel buildBottomBar() {
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Color.LIGHT_GRAY), new EmptyBorder(10, 14, 10, 14)));
        bottom.add(status, BorderLayout.CENTER);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton cancel = button("취소", this::dispose);
        createBtn.setFocusable(false);
        createBtn.setFont(createBtn.getFont().deriveFont(Font.BOLD, 13f));
        createBtn.addActionListener(e -> createAndClose());
        btns.add(cancel);
        btns.add(createBtn);
        bottom.add(btns, BorderLayout.EAST);
        return bottom;
    }

    private static JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        b.setFocusable(false);
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JSpinner posSpinner() {
        JSpinner s = new JSpinner(new SpinnerNumberModel(0, 0, 10000, 10));
        s.setPreferredSize(new Dimension(80, 26));
        return s;
    }

    private static JSpinner sizeSpinner() {
        JSpinner s = new JSpinner(new SpinnerNumberModel(100, 10, 10000, 10));
        s.setPreferredSize(new Dimension(80, 26));
        return s;
    }

    // ------------------------------------------------------------------
    // 선택한 부품 ↔ 입력 칸
    // ------------------------------------------------------------------

    private BoxPart selected() {
        int i = partList.getSelectedIndex();
        return i < 0 ? null : listModel.get(i);
    }

    /** 칸에서 값을 바꾸면 선택한 부품에 바로 반영한다. */
    private void wireEditor() {
        javax.swing.event.ChangeListener onSpin = e -> {
            BoxPart p = selected();
            if (p == null || syncing) return;
            p.x = num(xSpin); p.y = num(ySpin); p.z = num(zSpin);
            p.w = num(wSpin); p.d = num(dSpin); p.h = num(hSpin);
            rebuild();
        };
        for (JSpinner s : new JSpinner[]{xSpin, ySpin, zSpin, wSpin, dSpin, hSpin}) s.addChangeListener(onSpin);

        partName.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void changed() {
                BoxPart p = selected();
                if (p == null || syncing) return;
                p.name = partName.getText();
                partList.repaint();
            }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
        });
    }

    private static double num(JSpinner s) { return ((Number) s.getValue()).doubleValue(); }

    private void loadEditor() {
        BoxPart p = selected();
        syncing = true;
        boolean on = p != null;
        for (JComponent c : new JComponent[]{xSpin, ySpin, zSpin, wSpin, dSpin, hSpin, partName, colorBtn}) c.setEnabled(on);
        if (on) {
            partName.setText(p.name);
            xSpin.setValue((int) Math.round(p.x));
            ySpin.setValue((int) Math.round(p.y));
            zSpin.setValue((int) Math.round(p.z));
            wSpin.setValue((int) Math.round(p.w));
            dSpin.setValue((int) Math.round(p.d));
            hSpin.setValue((int) Math.round(p.h));
        } else {
            partName.setText("");
        }
        syncing = false;
    }

    private void setSelectedColor(int rgb) {
        BoxPart p = selected();
        if (p == null) return;
        p.rgb = rgb & 0xFFFFFF;
        partList.repaint();
        rebuild();
    }

    // ------------------------------------------------------------------
    // 부품 추가 / 복제 / 대칭 / 삭제
    // ------------------------------------------------------------------

    private void refillList(int selectIndex) {
        listModel.clear();
        for (BoxPart p : parts) listModel.addElement(p);
        if (!parts.isEmpty()) partList.setSelectedIndex(Math.max(0, Math.min(selectIndex, parts.size() - 1)));
        loadEditor();
    }

    private void addPart() {
        parts.add(new BoxPart("부품 " + (parts.size() + 1), 0, 0, 0, 400, 400, 400, SWATCHES[0]));
        refillList(parts.size() - 1);
        rebuild();
    }

    private void duplicatePart() {
        BoxPart p = selected();
        if (p == null) return;
        BoxPart copy = p.copy();
        copy.name = p.name + " 복사";
        copy.x += 100;   // 겹쳐 있으면 복사했는지 알 수 없으므로 조금 옮겨 둔다
        parts.add(copy);
        refillList(parts.size() - 1);
        rebuild();
    }

    /** 부품 전체의 가운데를 기준으로 거울처럼 복사한다. 다리 4개를 만들 때 쓴다. */
    private void mirrorPart(boolean leftRight) {
        BoxPart p = selected();
        double[] b = BoxPart.bounds(parts);
        if (p == null || b == null) return;
        BoxPart m = p.copy();
        if (leftRight) {
            m.x = 2 * b[0] + b[3] - p.x - p.w;
            m.name = p.name + " (좌우)";
        } else {
            m.y = 2 * b[1] + b[4] - p.y - p.d;
            m.name = p.name + " (앞뒤)";
        }
        parts.add(m);
        refillList(parts.size() - 1);
        rebuild();
    }

    private void deletePart() {
        int i = partList.getSelectedIndex();
        if (i < 0) return;
        parts.remove(i);
        refillList(i);
        rebuild();
    }

    // ------------------------------------------------------------------
    // 형상 만들기
    // ------------------------------------------------------------------

    private void rebuild() {
        double[] b = BoxPart.bounds(parts);
        currentShape = CustomShape.fromParts(parts, MAX_CELLS);
        if (b == null) {
            preview.setShape(null, 1000, 600, 800);
            status.setText("부품이 없습니다. [부품 추가]를 누르거나 위의 예시로 시작하세요.");
            createBtn.setEnabled(false);
        } else {
            preview.setShape(currentShape, b[3], b[4], b[5]);
            status.setText(String.format("가구 크기: %.0f × %.0f × %.0f mm   |   부품 %d개",
                    b[3], b[4], b[5], parts.size()));
            createBtn.setEnabled(true);
        }
        repaintViews();
    }

    private void repaintViews() {
        frontView.refit();
        topView.refit();
        frontView.repaint();
        topView.repaint();
    }

    private void createAndClose() {
        double[] b = BoxPart.bounds(parts);
        if (b == null || currentShape == null) return;
        String name = furnitureName.getText().trim();
        if (name.isEmpty()) name = "커스텀 가구";

        Furniture f = new Furniture(Furniture.Type.CUSTOM, 0, 0);
        f.setName(name);
        f.setWidth(b[3]);
        f.setDepth(b[4]);
        f.setHeight(b[5]);
        f.setRgb(parts.get(0).rgb);
        f.setCustomShape(currentShape);
        f.setParts(parts);
        onCreate.accept(f);
        dispose();
    }

    // ------------------------------------------------------------------
    // 앞모습(X-Z) / 윗모습(X-Y) 그림. 부품을 눌러 고르고 끌어서 옮긴다.
    // ------------------------------------------------------------------

    private final class OrthoView extends JPanel {
        private final boolean front;      // true: 앞에서 본 모습(가로 X, 높이 Z), false: 위에서 본 모습(가로 X, 깊이 Y)
        private double extA = 1000, extB = 1000;   // 그림에 담는 범위 (mm)
        private boolean dragging;
        private BoxPart dragPart;
        private Point dragFrom;
        private double startA, startB;

        OrthoView(boolean front) {
            this.front = front;
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createLineBorder(Color.LIGHT_GRAY));
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));

            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (!SwingUtilities.isLeftMouseButton(e)) return;
                    BoxPart hit = partAt(e.getPoint());
                    if (hit == null) return;
                    partList.setSelectedIndex(parts.indexOf(hit));
                    dragging = true;
                    dragPart = hit;
                    dragFrom = e.getPoint();
                    startA = hit.x;
                    startB = front ? hit.z : hit.y;
                }

                @Override public void mouseDragged(MouseEvent e) {
                    if (!dragging || dragPart == null) return;
                    double s = scale();
                    double da = (e.getX() - dragFrom.x) / s;
                    double db = (e.getY() - dragFrom.y) / s;
                    dragPart.x = Math.max(0, snap(startA + da));
                    if (front) dragPart.z = Math.max(0, snap(startB - db));   // 화면 아래 = 낮은 곳
                    else dragPart.y = Math.max(0, snap(startB + db));         // 화면 위 = 뒤쪽
                    loadEditor();
                    rebuild();
                }

                @Override public void mouseReleased(MouseEvent e) {
                    dragging = false;
                    dragPart = null;
                    repaintViews();
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        private double snap(double v) { return Math.round(v / SNAP_MM) * SNAP_MM; }

        /** 그림 범위를 부품 크기에 맞춘다. 끄는 동안은 그림이 흔들리지 않도록 그대로 둔다. */
        void refit() {
            if (dragging) return;
            double maxA = 0, maxB = 0;
            for (BoxPart p : parts) {
                maxA = Math.max(maxA, p.x + p.w);
                maxB = Math.max(maxB, front ? p.z + p.h : p.y + p.d);
            }
            extA = Math.max(1000, maxA * 1.15);
            extB = Math.max(1000, maxB * 1.15);
        }

        private static final int MARGIN = 28;

        private double scale() {
            double w = Math.max(60, getWidth() - 2 * MARGIN);
            double h = Math.max(60, getHeight() - 2 * MARGIN);
            return Math.min(w / extA, h / extB);
        }

        private Rectangle rectOf(BoxPart p) {
            double s = scale();
            double a = p.x, aLen = p.w;
            double b = front ? p.z : p.y, bLen = front ? p.h : p.d;
            int sx = (int) Math.round(MARGIN + a * s);
            int sy = front
                    ? (int) Math.round(MARGIN + (extB - (b + bLen)) * s)   // 위쪽이 높은 곳
                    : (int) Math.round(MARGIN + b * s);                    // 위쪽이 뒤쪽
            return new Rectangle(sx, sy, Math.max(2, (int) Math.round(aLen * s)), Math.max(2, (int) Math.round(bLen * s)));
        }

        private BoxPart partAt(Point pt) {
            BoxPart sel = selected();
            if (sel != null && rectOf(sel).contains(pt)) return sel;   // 겹쳐 있어도 고른 부품을 우선
            for (int i = parts.size() - 1; i >= 0; i--) {
                if (rectOf(parts.get(i)).contains(pt)) return parts.get(i);
            }
            return null;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double s = scale();

            // 격자: 100mm마다 연하게, 500mm마다 진하게
            for (int mm = 0; mm <= extA; mm += 100) {
                g.setColor(mm % 500 == 0 ? new Color(205, 210, 220) : new Color(238, 240, 245));
                int x = (int) Math.round(MARGIN + mm * s);
                g.drawLine(x, MARGIN, x, (int) Math.round(MARGIN + extB * s));
            }
            for (int mm = 0; mm <= extB; mm += 100) {
                g.setColor(mm % 500 == 0 ? new Color(205, 210, 220) : new Color(238, 240, 245));
                int y = (int) Math.round(MARGIN + mm * s);
                g.drawLine(MARGIN, y, (int) Math.round(MARGIN + extA * s), y);
            }

            BoxPart sel = selected();
            for (BoxPart p : parts) {
                Rectangle r = rectOf(p);
                Color base = new Color(p.rgb);
                g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), 190));
                g.fillRect(r.x, r.y, r.width, r.height);
                g.setColor(base.darker());
                g.setStroke(new BasicStroke(1f));
                g.drawRect(r.x, r.y, r.width, r.height);
            }
            if (sel != null) {
                Rectangle r = rectOf(sel);
                g.setColor(new Color(0x09, 0x69, 0xda));
                g.setStroke(new BasicStroke(2.2f));
                g.drawRect(r.x - 1, r.y - 1, r.width + 2, r.height + 2);
            }

            g.setColor(Color.DARK_GRAY);
            g.setFont(getFont().deriveFont(Font.BOLD, 12f));
            g.drawString(front ? "앞모습 (위가 높은 곳)" : "윗모습 (아래쪽이 앞)", 8, 18);
            g.dispose();
        }
    }

    /** 목록에 부품 색을 작은 네모로 보여 준다. */
    private record ColorIcon(int rgb) implements Icon {
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            g.setColor(new Color(rgb));
            g.fillRect(x, y + 1, 12, 12);
            g.setColor(Color.GRAY);
            g.drawRect(x, y + 1, 12, 12);
        }
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 14; }
    }
}
