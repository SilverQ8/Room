package com.roomplanner.ui;

import com.roomplanner.model.CustomShape;
import com.roomplanner.model.CustomShape.Face;
import com.roomplanner.model.Furniture;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/**
 * 가구 치수(가로·깊이·높이)에 맞춘 육면체 전개도(6면) 위에 직접 그리거나
 * 기존 도면 이미지를 불러와 실루엣 교집합으로 3D 커스텀 가구를 즉시 생성하는 다이얼로그.
 */
public class CustomFurnitureDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x1a, 0x1e, 0x24);
    private static final Color PANEL_BG = new Color(0x22, 0x27, 0x30);
    private static final Color CARD_BG = new Color(0x2b, 0x31, 0x3c);
    private static final Color BORDER_COLOR = new Color(0x3d, 0x44, 0x4d);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x8b, 0x94, 0x9e);
    private static final Color ACCENT_BLUE = new Color(0x58, 0xa6, 0xff);
    private static final Color ACCENT_GREEN = new Color(0x3f, 0xb9, 0x50);

    private static final int FACE_TEX_MAX = 240; // 각 면 내부 드로잉 캔버스 최대 픽셀 해상도

    private enum DrawTool {
        BRUSH("브러시"),
        RECT("사각형"),
        LINE("직선"),
        ERASER("지우개");

        final String label;
        DrawTool(String label) { this.label = label; }
    }

    private final Consumer<Furniture> onCreateFurniture;

    // 치수 및 메타데이터 입력
    private final JTextField nameField = new JTextField("내 커스텀 가구", 14);
    private final JSpinner widthSpin = new JSpinner(new SpinnerNumberModel(1000, 100, 4000, 50));
    private final JSpinner depthSpin = new JSpinner(new SpinnerNumberModel(600, 100, 4000, 50));
    private final JSpinner heightSpin = new JSpinner(new SpinnerNumberModel(800, 100, 4000, 50));

    // 그리기 상태
    private DrawTool drawTool = DrawTool.BRUSH;
    private Color brushColor = new Color(0x8B, 0x5A, 0x2B);
    private int brushSize = 14;
    private final JCheckBox snapCellsCheck = new JCheckBox("칸 보정", true);
    private final JCheckBox fillOutlineCheck = new JCheckBox("외곽선 내부 자동 채우기");
    private final JComboBox<Face> importFaceCombo = new JComboBox<>(Face.values());

    // 6개 면의 드로잉 버퍼 + 실행 취소 스택
    private final BufferedImage[] faceBuffers = new BufferedImage[6];
    private final Deque<BufferedImage[]> undoStack = new ArrayDeque<>();
    private CustomShape currentShape;

    // 뷰 컴포넌트
    private final NetCanvas netCanvas = new NetCanvas();
    private final VoxelPreview3D preview3D = new VoxelPreview3D();
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton createBtn = new JButton("도면에 가구 바로 생성");

    public CustomFurnitureDialog(JFrame parent, Consumer<Furniture> onCreateFurniture) {
        super(parent, "육면체 전개도로 커스텀 가구 만들기", true);
        this.onCreateFurniture = onCreateFurniture;

        setSize(1180, 760);
        setMinimumSize(new Dimension(980, 620));
        setLocationRelativeTo(parent);
        setLayout(new BorderLayout());
        getContentPane().setBackground(BG_DARK);

        initFaceBuffers(false);

        add(buildTopArea(), BorderLayout.NORTH);
        add(buildCenterArea(), BorderLayout.CENTER);
        add(buildBottomBar(), BorderLayout.SOUTH);

        rebuildShape();
    }

    private double getWidthMm() { return ((Number) widthSpin.getValue()).doubleValue(); }
    private double getDepthMm() { return ((Number) depthSpin.getValue()).doubleValue(); }
    private double getHeightMm() { return ((Number) heightSpin.getValue()).doubleValue(); }

    // ------------------------------------------------------------------
    // UI 조립
    // ------------------------------------------------------------------

    private JPanel buildTopArea() {
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBackground(PANEL_BG);
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR));

        // 1행: 가구 이름, 가로/깊이/높이(mm), 예시 프리셋
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        row1.setOpaque(false);

        JLabel title = new JLabel("전개도 가구 제작");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 14f));
        title.setForeground(ACCENT_BLUE);
        row1.add(title);

        row1.add(label("이름:"));
        nameField.setPreferredSize(new Dimension(130, 26));
        row1.add(nameField);

        row1.add(label("가로 W(mm):"));
        styleSpinner(widthSpin);
        row1.add(widthSpin);

        row1.add(label("깊이 D(mm):"));
        styleSpinner(depthSpin);
        row1.add(depthSpin);

        row1.add(label("높이 H(mm):"));
        styleSpinner(heightSpin);
        row1.add(heightSpin);

        widthSpin.addChangeListener(e -> onDimensionsChanged());
        depthSpin.addChangeListener(e -> onDimensionsChanged());
        heightSpin.addChangeListener(e -> onDimensionsChanged());

        row1.add(Box.createHorizontalStrut(8));
        row1.add(label("예시:"));
        row1.add(smallButton("의자", () -> applyPreset("chair")));
        row1.add(smallButton("책상", () -> applyPreset("desk")));
        row1.add(smallButton("아치 선반", () -> applyPreset("arch")));

        // 2행: 그리기 도구, 색상, 굵기, 이미지 불러오기/내보내기
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        row2.setOpaque(false);
        row2.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR));

        ButtonGroup toolGroup = new ButtonGroup();
        for (DrawTool t : DrawTool.values()) {
            JToggleButton tb = new JToggleButton(t.label, t == drawTool);
            tb.setFocusable(false);
            tb.addActionListener(e -> drawTool = t);
            toolGroup.add(tb);
            row2.add(tb);
        }

        row2.add(label("굵기:"));
        JComboBox<String> sizeCombo = new JComboBox<>(new String[]{"얇게", "보통", "굵게", "아주 굵게"});
        sizeCombo.setSelectedIndex(1);
        sizeCombo.setFocusable(false);
        sizeCombo.addActionListener(e -> {
            int[] sizes = {6, 14, 24, 38};
            brushSize = sizes[sizeCombo.getSelectedIndex()];
        });
        row2.add(sizeCombo);

        // 빠른 색상 스와치
        int[] swatches = {0x8B5A2B, 0x5C4033, 0x4A90E2, 0x5C6BC0, 0xD9534F, 0x4CAF50, 0x37474F, 0xD8D2C5};
        JPanel swatchBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        swatchBar.setOpaque(false);
        for (int rgb : swatches) {
            JButton sb = new JButton();
            sb.setPreferredSize(new Dimension(20, 20));
            sb.setBackground(new Color(rgb));
            sb.setOpaque(true);
            sb.setBorderPainted(true);
            sb.setBorder(new LineBorder(Color.LIGHT_GRAY, 1));
            sb.setFocusable(false);
            sb.addActionListener(e -> {
                brushColor = new Color(rgb);
                if (drawTool == DrawTool.ERASER) drawTool = DrawTool.BRUSH;
            });
            swatchBar.add(sb);
        }
        JButton customColorBtn = smallButton("색상...", () -> {
            Color chosen = JColorChooser.showDialog(this, "브러시 색상", brushColor);
            if (chosen != null) brushColor = chosen;
        });
        swatchBar.add(customColorBtn);
        row2.add(swatchBar);

        snapCellsCheck.setOpaque(false);
        snapCellsCheck.setForeground(TEXT_LIGHT);
        snapCellsCheck.setFocusable(false);
        snapCellsCheck.setToolTipText("페인트가 조금이라도 닿은 칸은 칸 전체를 색칠합니다. 3D 가구의 블록 한 칸이 이 한 칸과 같습니다.");
        snapCellsCheck.addActionListener(e -> netCanvas.repaint());
        row2.add(snapCellsCheck);

        fillOutlineCheck.setOpaque(false);
        fillOutlineCheck.setForeground(TEXT_LIGHT);
        fillOutlineCheck.setFocusable(false);
        fillOutlineCheck.setToolTipText("외곽선만 그린 도면이나 선화 이미지를 불러왔을 때 안쪽을 자동으로 채웁니다.");
        fillOutlineCheck.addActionListener(e -> rebuildShape());
        row2.add(fillOutlineCheck);

        row2.add(smallButton("실행 취소", this::undo));
        row2.add(smallButton("전체 지우기", this::clearAll));

        // 3행: 도면 이미지 불러오기 / 템플릿 저장
        JPanel row3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        row3.setOpaque(false);
        row3.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR));

        JButton importNetBtn = smallButton("전체 전개도 이미지 불러오기...", this::importFullNetImage);
        importNetBtn.setForeground(new Color(0x09, 0x69, 0xda));
        row3.add(importNetBtn);

        row3.add(label("또는 특정 면에 도면 넣기:"));
        importFaceCombo.setSelectedItem(Face.FRONT);
        importFaceCombo.setFocusable(false);
        row3.add(importFaceCombo);
        row3.add(smallButton("해당 면 이미지 넣기...", this::importSingleFaceImage));

        row3.add(Box.createHorizontalStrut(10));
        row3.add(smallButton("전개도 템플릿 PNG 저장...", this::exportNetTemplate));

        JLabel tip = new JLabel("  ※ 그리지 않은 면은 자동으로 전체 채움 처리됩니다. 앞면·옆면·윗면에 실루엣을 그리면 교집합으로 3D 가구가 깎입니다.");
        tip.setForeground(TEXT_MUTED);
        tip.setFont(tip.getFont().deriveFont(11f));
        row3.add(tip);

        top.add(row1);
        top.add(row2);
        top.add(row3);
        return top;
    }

    private JSplitPane buildCenterArea() {
        JPanel leftWrap = new JPanel(new BorderLayout());
        leftWrap.setBackground(BG_DARK);
        leftWrap.setBorder(new EmptyBorder(8, 8, 8, 4));
        leftWrap.add(netCanvas, BorderLayout.CENTER);

        JPanel rightWrap = new JPanel(new BorderLayout());
        rightWrap.setBackground(PANEL_BG);
        rightWrap.setBorder(new CompoundBorder(
                new EmptyBorder(8, 4, 8, 8),
                new LineBorder(BORDER_COLOR, 1)
        ));

        JLabel pTitle = new JLabel("  실시간 3D 미리보기 (드래그: 회전)");
        pTitle.setForeground(TEXT_LIGHT);
        pTitle.setFont(pTitle.getFont().deriveFont(Font.BOLD, 12f));
        pTitle.setBorder(new EmptyBorder(8, 6, 8, 6));
        pTitle.setOpaque(true);
        pTitle.setBackground(CARD_BG);
        rightWrap.add(pTitle, BorderLayout.NORTH);
        rightWrap.add(preview3D, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftWrap, rightWrap);
        split.setResizeWeight(0.68);
        split.setDividerSize(6);
        split.setBorder(null);
        split.setBackground(BG_DARK);
        return split;
    }

    private JPanel buildBottomBar() {
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(PANEL_BG);
        bottom.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR),
                new EmptyBorder(10, 14, 10, 14)
        ));

        statusLabel.setForeground(TEXT_LIGHT);
        bottom.add(statusLabel, BorderLayout.WEST);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);

        JButton cancelBtn = new JButton("취소");
        cancelBtn.setFocusable(false);
        cancelBtn.addActionListener(e -> dispose());

        createBtn.setFocusable(false);
        createBtn.setFont(createBtn.getFont().deriveFont(Font.BOLD, 13f));
        createBtn.setBackground(ACCENT_GREEN);
        createBtn.setForeground(Color.WHITE);
        createBtn.setOpaque(true);
        createBtn.addActionListener(e -> createAndClose());

        btns.add(cancelBtn);
        btns.add(createBtn);
        bottom.add(btns, BorderLayout.EAST);
        return bottom;
    }

    private JLabel label(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(TEXT_LIGHT);
        return l;
    }

    private void styleSpinner(JSpinner sp) {
        sp.setPreferredSize(new Dimension(78, 26));
    }

    private JButton smallButton(String text, Runnable action) {
        JButton b = new JButton(text);
        b.setFocusable(false);
        b.addActionListener(e -> action.run());
        return b;
    }

    // ------------------------------------------------------------------
    // 면 버퍼 관리 및 실루엣 → 3D 변환
    // ------------------------------------------------------------------

    private void initFaceBuffers(boolean preserveExisting) {
        double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();
        double maxDim = Math.max(1.0, Math.max(w, Math.max(d, h)));

        for (Face f : Face.values()) {
            double fw = faceWorldWidth(f, w, d);
            double fh = faceWorldHeight(f, d, h);
            int pw = Math.max(32, (int) Math.round(fw / maxDim * FACE_TEX_MAX));
            int ph = Math.max(32, (int) Math.round(fh / maxDim * FACE_TEX_MAX));

            BufferedImage next = createBlankFace(pw, ph);
            BufferedImage old = faceBuffers[f.ordinal()];
            if (preserveExisting && old != null) {
                Graphics2D g = next.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(old, 0, 0, pw, ph, null);
                g.dispose();
            }
            faceBuffers[f.ordinal()] = next;
        }
    }

    private static BufferedImage createBlankFace(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }

    private static double faceWorldWidth(Face f, double w, double d) {
        return switch (f) {
            case TOP, BOTTOM, FRONT, BACK -> w;
            case LEFT, RIGHT -> d;
        };
    }

    private static double faceWorldHeight(Face f, double d, double h) {
        return switch (f) {
            case TOP, BOTTOM -> d;
            case LEFT, FRONT, RIGHT, BACK -> h;
        };
    }

    private void onDimensionsChanged() {
        initFaceBuffers(true);
        rebuildShape();
        netCanvas.repaint();
    }

    private void pushUndo() {
        BufferedImage[] copy = new BufferedImage[6];
        for (int i = 0; i < 6; i++) {
            BufferedImage src = faceBuffers[i];
            BufferedImage dst = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = dst.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            copy[i] = dst;
        }
        undoStack.push(copy);
        if (undoStack.size() > 30) undoStack.removeLast();
    }

    private void undo() {
        if (undoStack.isEmpty()) return;
        BufferedImage[] prev = undoStack.pop();
        System.arraycopy(prev, 0, faceBuffers, 0, 6);
        rebuildShape();
        netCanvas.repaint();
    }

    private void clearAll() {
        pushUndo();
        initFaceBuffers(false);
        rebuildShape();
        netCanvas.repaint();
    }

    private void rebuildShape() {
        double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();
        currentShape = CustomShape.fromNetFaces(
                faceBuffers, w, d, h,
                brushColor.getRGB() & 0xFFFFFF,
                fillOutlineCheck.isSelected()
        );
        preview3D.setShape(currentShape, w, d, h);

        int count = currentShape.filledCount();
        if (count == 0) {
            statusLabel.setText("⚠ 실루엣 교집합이 비어 있습니다. 앞면/옆면/윗면의 높이나 위치가 서로 겹치게 그려 주세요.");
            statusLabel.setForeground(new Color(0xf8, 0x51, 0x49));
            createBtn.setEnabled(false);
        } else {
            statusLabel.setText(String.format("치수: %.0f × %.0f × %.0f mm   |   복셀 해상도: %d×%d×%d (%d 블록)",
                    w, d, h, currentShape.getNx(), currentShape.getNy(), currentShape.getNz(), count));
            statusLabel.setForeground(TEXT_LIGHT);
            createBtn.setEnabled(true);
        }
        netCanvas.repaint();
    }

    private void createAndClose() {
        if (currentShape == null || currentShape.isEmpty()) {
            JOptionPane.showMessageDialog(this, "생성할 3D 형상이 비어 있습니다.", "알림", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String name = nameField.getText().trim();
        if (name.isEmpty()) name = "커스텀 가구";

        Furniture f = new Furniture(Furniture.Type.CUSTOM, 0, 0);
        f.setName(name);
        f.setWidth(getWidthMm());
        f.setDepth(getDepthMm());
        f.setHeight(getHeightMm());
        f.setRgb(brushColor.getRGB() & 0xFFFFFF);
        f.setCustomShape(currentShape);

        onCreateFurniture.accept(f);
        dispose();
    }

    // ------------------------------------------------------------------
    // 도면 이미지 불러오기 / 템플릿 PNG 내보내기 / 예시 프리셋
    // ------------------------------------------------------------------

    private void importFullNetImage() {
        JFileChooser fc = imageChooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            BufferedImage img = ImageIO.read(fc.getSelectedFile());
            if (img == null) throw new IOException("지원하지 않는 이미지 형식입니다.");
            pushUndo();

            double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();
            double totalW = 2 * w + 2 * d;
            double totalH = h + 2 * d;

            // 십자형 전개도의 각 면 정규화 영역에서 이미지를 크롭하여 각 면 버퍼에 복사
            for (Face face : Face.values()) {
                Rectangle2D.Double nr = netFaceWorldRect(face, w, d, h);
                int sx = (int) Math.round(nr.x / totalW * img.getWidth());
                int sy = (int) Math.round(nr.y / totalH * img.getHeight());
                int sw = Math.max(1, (int) Math.round(nr.width / totalW * img.getWidth()));
                int sh = Math.max(1, (int) Math.round(nr.height / totalH * img.getHeight()));

                sx = Math.max(0, Math.min(img.getWidth() - 1, sx));
                sy = Math.max(0, Math.min(img.getHeight() - 1, sy));
                sw = Math.min(img.getWidth() - sx, sw);
                sh = Math.min(img.getHeight() - sy, sh);

                BufferedImage dst = faceBuffers[face.ordinal()];
                Graphics2D g = dst.createGraphics();
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, dst.getWidth(), dst.getHeight());
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                // 테두리 선 노이즈를 피하기 위해 2px 안쪽 여백을 살짝 트리밍
                int padX = sw > 12 ? 2 : 0;
                int padY = sh > 12 ? 2 : 0;
                g.drawImage(img, 0, 0, dst.getWidth(), dst.getHeight(),
                        sx + padX, sy + padY, sx + sw - padX, sy + sh - padY, null);
                g.dispose();
            }

            rebuildShape();
            netCanvas.repaint();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "이미지 불러오기 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void importSingleFaceImage() {
        Face target = (Face) importFaceCombo.getSelectedItem();
        if (target == null) return;
        JFileChooser fc = imageChooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            BufferedImage img = ImageIO.read(fc.getSelectedFile());
            if (img == null) throw new IOException("지원하지 않는 이미지 형식입니다.");
            pushUndo();

            BufferedImage dst = faceBuffers[target.ordinal()];
            Graphics2D g = dst.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, dst.getWidth(), dst.getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, dst.getWidth(), dst.getHeight(), null);
            g.dispose();

            rebuildShape();
            netCanvas.repaint();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "이미지 불러오기 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void exportNetTemplate() {
        JFileChooser fc = new JFileChooser(new File("."));
        fc.setFileFilter(new FileNameExtensionFilter("PNG 이미지 (*.png)", "png"));
        fc.setSelectedFile(new File("furniture-net-template.png"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = fc.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".png")) {
            file = new File(file.getPath() + ".png");
        }
        try {
            double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();
            double totalW = 2 * w + 2 * d;
            double totalH = h + 2 * d;
            double pxPerMm = 1200.0 / Math.max(totalW, totalH);
            int imgW = Math.max(200, (int) Math.round(totalW * pxPerMm));
            int imgH = Math.max(200, (int) Math.round(totalH * pxPerMm));

            BufferedImage out = new BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.setColor(new Color(0xF0, 0xF2, 0xF5));
            g.fillRect(0, 0, imgW, imgH);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            for (Face face : Face.values()) {
                Rectangle2D.Double nr = netFaceWorldRect(face, w, d, h);
                int rx = (int) Math.round(nr.x * pxPerMm);
                int ry = (int) Math.round(nr.y * pxPerMm);
                int rw = (int) Math.round(nr.width * pxPerMm);
                int rh = (int) Math.round(nr.height * pxPerMm);

                // 현재 그린 내용 포함해서 내보내기
                g.drawImage(faceBuffers[face.ordinal()], rx, ry, rw, rh, null);
                g.setColor(new Color(0x90, 0x98, 0xA2));
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{6f, 4f}, 0f));
                g.drawRect(rx, ry, rw, rh);
            }
            g.dispose();
            ImageIO.write(out, "png", file);
            JOptionPane.showMessageDialog(this,
                    "전개도 템플릿을 저장했습니다.\n외부 그림판/포토샵에서 색칠한 뒤 [전체 전개도 이미지 불러오기]로 넣으면 바로 3D 가구가 생성됩니다.\n\n" + file.getAbsolutePath(),
                    "저장 완료", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "저장 실패: " + ex.getMessage(), "오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    private JFileChooser imageChooser() {
        JFileChooser fc = new JFileChooser(new File("."));
        fc.setFileFilter(new FileNameExtensionFilter("이미지 파일 (PNG, JPG, BMP)", "png", "jpg", "jpeg", "bmp"));
        return fc;
    }

    private void applyPreset(String preset) {
        pushUndo();
        switch (preset) {
            case "chair" -> {
                nameField.setText("커스텀 의자");
                widthSpin.setValue(550);
                depthSpin.setValue(550);
                heightSpin.setValue(850);
                initFaceBuffers(false);
                // 앞면: 등받이 + 좌판 + 양쪽 다리
                drawOnFace(Face.FRONT, (g, w, h) -> {
                    g.setColor(new Color(0x4A, 0x90, 0xE2));
                    g.fillRect(0, 0, w, (int) (h * 0.52)); // 등받이+좌판
                    g.setColor(new Color(0x5C, 0x40, 0x33));
                    g.fillRect(0, (int) (h * 0.45), (int) (w * 0.16), (int) (h * 0.55));
                    g.fillRect((int) (w * 0.84), (int) (h * 0.45), (int) (w * 0.16), (int) (h * 0.55));
                });
                // 왼쪽면: L자 형태 (왼쪽=뒤쪽 등받이, 오른쪽=앞쪽 좌판, 앞뒤 다리)
                drawOnFace(Face.LEFT, (g, w, h) -> {
                    g.setColor(new Color(0x4A, 0x90, 0xE2));
                    g.fillRect(0, 0, (int) (w * 0.18), (int) (h * 0.52)); // 뒤쪽 등받이
                    g.fillRect(0, (int) (h * 0.44), w, (int) (h * 0.12)); // 좌판
                    g.setColor(new Color(0x5C, 0x40, 0x33));
                    g.fillRect(0, (int) (h * 0.52), (int) (w * 0.16), (int) (h * 0.48));
                    g.fillRect((int) (w * 0.84), (int) (h * 0.52), (int) (w * 0.16), (int) (h * 0.48));
                });
            }
            case "desk" -> {
                nameField.setText("커스텀 책상");
                widthSpin.setValue(1200);
                depthSpin.setValue(600);
                heightSpin.setValue(750);
                initFaceBuffers(false);
                // 앞면: 상판 + 양쪽 다리
                drawOnFace(Face.FRONT, (g, w, h) -> {
                    g.setColor(new Color(0x8B, 0x5A, 0x2B));
                    g.fillRect(0, 0, w, (int) (h * 0.14));
                    g.setColor(new Color(0x37, 0x47, 0x4F));
                    g.fillRect((int) (w * 0.04), (int) (h * 0.14), (int) (w * 0.10), (int) (h * 0.86));
                    g.fillRect((int) (w * 0.86), (int) (h * 0.14), (int) (w * 0.10), (int) (h * 0.86));
                });
                // 왼쪽면: 상판 + 앞뒤 다리
                drawOnFace(Face.LEFT, (g, w, h) -> {
                    g.setColor(new Color(0x8B, 0x5A, 0x2B));
                    g.fillRect(0, 0, w, (int) (h * 0.14));
                    g.setColor(new Color(0x37, 0x47, 0x4F));
                    g.fillRect((int) (w * 0.06), (int) (h * 0.14), (int) (w * 0.14), (int) (h * 0.86));
                    g.fillRect((int) (w * 0.80), (int) (h * 0.14), (int) (w * 0.14), (int) (h * 0.86));
                });
            }
            case "arch" -> {
                nameField.setText("아치형 선반");
                widthSpin.setValue(900);
                depthSpin.setValue(400);
                heightSpin.setValue(1600);
                initFaceBuffers(false);
                // 앞면: 아치형 외곽 + 선반 3단
                drawOnFace(Face.FRONT, (g, w, h) -> {
                    g.setColor(new Color(0xD8, 0xC2, 0xA8));
                    g.fillArc(0, 0, w, w, 0, 180);
                    g.fillRect(0, w / 2, w, h - w / 2);
                    // 안쪽 구멍(선반 공간)
                    g.setColor(Color.WHITE);
                    int m = (int) (w * 0.14);
                    int shelfH = (int) (h * 0.05);
                    g.fillArc(m, m, w - 2 * m, w - 2 * m, 0, 180);
                    g.fillRect(m, w / 2, w - 2 * m, (int) (h * 0.25));
                    g.fillRect(m, (int) (h * 0.56), w - 2 * m, (int) (h * 0.18));
                    g.fillRect(m, (int) (h * 0.78), w - 2 * m, (int) (h * 0.16));
                    // 선반 가로대 보강
                    g.setColor(new Color(0xD8, 0xC2, 0xA8));
                    g.fillRect(0, (int) (h * 0.52), w, shelfH);
                    g.fillRect(0, (int) (h * 0.74), w, shelfH);
                });
            }
        }
        rebuildShape();
        netCanvas.repaint();
    }

    @FunctionalInterface
    private interface FacePainter {
        void paint(Graphics2D g, int w, int h);
    }

    private void drawOnFace(Face face, FacePainter painter) {
        BufferedImage img = faceBuffers[face.ordinal()];
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        painter.paint(g, img.getWidth(), img.getHeight());
        g.dispose();
    }

    /** 십자형 육면체 전개도에서의 각 면 위치(mm 기준). */
    private static Rectangle2D.Double netFaceWorldRect(Face face, double w, double d, double h) {
        return switch (face) {
            case TOP -> new Rectangle2D.Double(d, 0, w, d);
            case LEFT -> new Rectangle2D.Double(0, d, d, h);
            case FRONT -> new Rectangle2D.Double(d, d, w, h);
            case RIGHT -> new Rectangle2D.Double(d + w, d, d, h);
            case BACK -> new Rectangle2D.Double(d + w + d, d, w, h);
            case BOTTOM -> new Rectangle2D.Double(d, d + h, w, d);
        };
    }

    private boolean faceHasInk(Face face) {
        BufferedImage img = faceBuffers[face.ordinal()];
        int step = Math.max(1, Math.min(img.getWidth(), img.getHeight()) / 32);
        for (int y = 0; y < img.getHeight(); y += step) {
            for (int x = 0; x < img.getWidth(); x += step) {
                if (CustomShape.isInkPixel(img.getRGB(x, y))) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 중앙: 육면체 전개도 2D 드로잉 캔버스
    // ------------------------------------------------------------------

    private final class NetCanvas extends JPanel {
        private final Rectangle[] screenRects = new Rectangle[6];
        private Face activeFace;
        private Point dragStartTex;
        private Point dragCurrTex;
        private Point lastTex;

        NetCanvas() {
            setBackground(BG_DARK);
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));

            MouseAdapter ma = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (!SwingUtilities.isLeftMouseButton(e)) return;
                    Face hit = hitFace(e.getPoint());
                    if (hit == null) return;
                    pushUndo();
                    activeFace = hit;
                    Point tp = screenToFaceTex(hit, e.getPoint());
                    dragStartTex = tp;
                    dragCurrTex = tp;
                    lastTex = tp;
                    if (drawTool == DrawTool.BRUSH || drawTool == DrawTool.ERASER) {
                        strokeSegment(hit, tp, tp);
                        rebuildShape();
                    }
                    repaint();
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (activeFace == null) return;
                    Point tp = screenToFaceTex(activeFace, e.getPoint());
                    dragCurrTex = tp;
                    if (drawTool == DrawTool.BRUSH || drawTool == DrawTool.ERASER) {
                        strokeSegment(activeFace, lastTex, tp);
                        lastTex = tp;
                        rebuildShape();
                    }
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (activeFace == null) return;
                    Point tp = screenToFaceTex(activeFace, e.getPoint());
                    if (drawTool == DrawTool.RECT && dragStartTex != null) {
                        fillRectOnFace(activeFace, dragStartTex, tp);
                        rebuildShape();
                    } else if (drawTool == DrawTool.LINE && dragStartTex != null) {
                        strokeSegment(activeFace, dragStartTex, tp);
                        rebuildShape();
                    }
                    activeFace = null;
                    dragStartTex = null;
                    dragCurrTex = null;
                    lastTex = null;
                    repaint();
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        private void layoutFaces() {
            double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();
            double totalW = 2 * w + 2 * d;
            double totalH = h + 2 * d;

            int pad = 34;
            double availW = Math.max(60, getWidth() - pad * 2);
            double availH = Math.max(60, getHeight() - pad * 2);
            double scale = Math.min(availW / totalW, availH / totalH);

            double drawW = totalW * scale;
            double drawH = totalH * scale;
            double ox = (getWidth() - drawW) / 2.0;
            double oy = (getHeight() - drawH) / 2.0;

            for (Face f : Face.values()) {
                Rectangle2D.Double nr = netFaceWorldRect(f, w, d, h);
                int x = (int) Math.round(ox + nr.x * scale);
                int y = (int) Math.round(oy + nr.y * scale);
                int rw = Math.max(10, (int) Math.round(nr.width * scale));
                int rh = Math.max(10, (int) Math.round(nr.height * scale));
                screenRects[f.ordinal()] = new Rectangle(x, y, rw, rh);
            }
        }

        private Face hitFace(Point p) {
            layoutFaces();
            for (Face f : Face.values()) {
                Rectangle r = screenRects[f.ordinal()];
                if (r != null && r.contains(p)) return f;
            }
            return null;
        }

        private Point screenToFaceTex(Face f, Point p) {
            Rectangle r = screenRects[f.ordinal()];
            BufferedImage img = faceBuffers[f.ordinal()];
            double u = (p.x - r.x) / (double) r.width;
            double v = (p.y - r.y) / (double) r.height;
            u = Math.max(0.0, Math.min(1.0, u));
            v = Math.max(0.0, Math.min(1.0, v));
            return new Point((int) Math.round(u * (img.getWidth() - 1)), (int) Math.round(v * (img.getHeight() - 1)));
        }

        /** 이 면의 격자(칸) 개수 {가로, 세로}. 3D 복셀 해상도와 같아서 칸 하나가 블록 하나다. */
        int[] faceCells(Face f) {
            int[] r = CustomShape.computeResolution(getWidthMm(), getDepthMm(), getHeightMm(), 20);
            return switch (f) {
                case TOP, BOTTOM -> new int[]{r[0], r[2]};
                case FRONT, BACK -> new int[]{r[0], r[1]};
                case LEFT, RIGHT -> new int[]{r[2], r[1]};
            };
        }

        /** 칸 보정: 선분 a-b(굵기 반지름 radius)가 한 픽셀이라도 닿는 칸을 통째로 칠한다. */
        private void snapSegment(Face f, Point a, Point b, double radius, Color color) {
            BufferedImage img = faceBuffers[f.ordinal()];
            int[] cells = faceCells(f);
            double cw = img.getWidth() / (double) cells[0], ch = img.getHeight() / (double) cells[1];
            boolean[][] hit = new boolean[cells[0]][cells[1]];
            double len = Math.max(1, a.distance(b));
            int steps = (int) Math.ceil(len);
            for (int i = 0; i <= steps; i++) {
                double px = a.x + (b.x - a.x) * i / steps, py = a.y + (b.y - a.y) * i / steps;
                int c0 = (int) Math.max(0, Math.floor((px - radius) / cw)), c1 = (int) Math.min(cells[0] - 1, Math.floor((px + radius) / cw));
                int r0 = (int) Math.max(0, Math.floor((py - radius) / ch)), r1 = (int) Math.min(cells[1] - 1, Math.floor((py + radius) / ch));
                for (int c = c0; c <= c1; c++) {
                    for (int r = r0; r <= r1; r++) {
                        double dx = Math.max(Math.max(c * cw - px, 0), px - (c + 1) * cw);
                        double dy = Math.max(Math.max(r * ch - py, 0), py - (r + 1) * ch);
                        if (dx * dx + dy * dy <= radius * radius) hit[c][r] = true;
                    }
                }
            }
            fillCells(img, cells, hit, color);
        }

        private void snapRect(Face f, Point a, Point b, Color color) {
            BufferedImage img = faceBuffers[f.ordinal()];
            int[] cells = faceCells(f);
            double cw = img.getWidth() / (double) cells[0], ch = img.getHeight() / (double) cells[1];
            double x0 = Math.min(a.x, b.x), x1 = Math.max(a.x, b.x) + 1, y0 = Math.min(a.y, b.y), y1 = Math.max(a.y, b.y) + 1;
            boolean[][] hit = new boolean[cells[0]][cells[1]];
            for (int c = 0; c < cells[0]; c++) {
                for (int r = 0; r < cells[1]; r++) {
                    hit[c][r] = c * cw < x1 && (c + 1) * cw > x0 && r * ch < y1 && (r + 1) * ch > y0;
                }
            }
            fillCells(img, cells, hit, color);
        }

        private void fillCells(BufferedImage img, int[] cells, boolean[][] hit, Color color) {
            Graphics2D g = img.createGraphics();
            g.setColor(color);
            for (int c = 0; c < cells[0]; c++) {
                for (int r = 0; r < cells[1]; r++) {
                    if (!hit[c][r]) continue;
                    int x0 = (int) Math.round(c * img.getWidth() / (double) cells[0]);
                    int x1 = (int) Math.round((c + 1) * img.getWidth() / (double) cells[0]);
                    int y0 = (int) Math.round(r * img.getHeight() / (double) cells[1]);
                    int y1 = (int) Math.round((r + 1) * img.getHeight() / (double) cells[1]);
                    g.fillRect(x0, y0, x1 - x0, y1 - y0);
                }
            }
            g.dispose();
        }

        private void strokeSegment(Face f, Point a, Point b) {
            if (snapCellsCheck.isSelected()) {
                snapSegment(f, a, b, brushSize / 2.0, drawTool == DrawTool.ERASER ? Color.WHITE : brushColor);
                return;
            }
            BufferedImage img = faceBuffers[f.ordinal()];
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(drawTool == DrawTool.ERASER ? Color.WHITE : brushColor);
            g.setStroke(new BasicStroke(brushSize, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(a.x, a.y, b.x, b.y);
            g.dispose();
        }

        private void fillRectOnFace(Face f, Point a, Point b) {
            if (snapCellsCheck.isSelected()) {
                snapRect(f, a, b, brushColor);
                return;
            }
            BufferedImage img = faceBuffers[f.ordinal()];
            Graphics2D g = img.createGraphics();
            g.setColor(brushColor);
            int x = Math.min(a.x, b.x), y = Math.min(a.y, b.y);
            int rw = Math.abs(b.x - a.x), rh = Math.abs(b.y - a.y);
            g.fillRect(x, y, Math.max(1, rw), Math.max(1, rh));
            g.dispose();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            layoutFaces();
            double w = getWidthMm(), d = getDepthMm(), h = getHeightMm();

            for (Face face : Face.values()) {
                Rectangle r = screenRects[face.ordinal()];
                BufferedImage img = faceBuffers[face.ordinal()];
                if (r == null || img == null) continue;

                // 면 그림 렌더링
                g.drawImage(img, r.x, r.y, r.width, r.height, null);

                // 연한 보조 그리드 (100mm 간격)
                double fw = faceWorldWidth(face, w, d);
                double fh = faceWorldHeight(face, d, h);
                g.setColor(new Color(0, 0, 0, 22));
                g.setStroke(new BasicStroke(1f));
                double stepMm = Math.max(100, Math.round(Math.max(fw, fh) / 8.0 / 100.0) * 100);
                for (double gx = stepMm; gx < fw; gx += stepMm) {
                    int sx = r.x + (int) Math.round(gx / fw * r.width);
                    g.drawLine(sx, r.y, sx, r.y + r.height);
                }
                for (double gy = stepMm; gy < fh; gy += stepMm) {
                    int sy = r.y + (int) Math.round(gy / fh * r.height);
                    g.drawLine(r.x, sy, r.x + r.width, sy);
                }

                // 칸 보정이 켜져 있으면 실제 칸(블록) 경계를 보여 준다
                if (snapCellsCheck.isSelected()) {
                    int[] cells = faceCells(face);
                    g.setColor(new Color(0x09, 0x69, 0xda, 70));
                    for (int c = 1; c < cells[0]; c++) {
                        int sx = r.x + (int) Math.round(c * r.width / (double) cells[0]);
                        g.drawLine(sx, r.y, sx, r.y + r.height);
                    }
                    for (int rr = 1; rr < cells[1]; rr++) {
                        int sy = r.y + (int) Math.round(rr * r.height / (double) cells[1]);
                        g.drawLine(r.x, sy, r.x + r.width, sy);
                    }
                }

                // 사각형/직선 드래그 미리보기
                if (activeFace == face && dragStartTex != null && dragCurrTex != null
                        && (drawTool == DrawTool.RECT || drawTool == DrawTool.LINE)) {
                    int x1 = r.x + (int) Math.round(dragStartTex.x / (double) (img.getWidth() - 1) * r.width);
                    int y1 = r.y + (int) Math.round(dragStartTex.y / (double) (img.getHeight() - 1) * r.height);
                    int x2 = r.x + (int) Math.round(dragCurrTex.x / (double) (img.getWidth() - 1) * r.width);
                    int y2 = r.y + (int) Math.round(dragCurrTex.y / (double) (img.getHeight() - 1) * r.height);
                    g.setColor(new Color(brushColor.getRed(), brushColor.getGreen(), brushColor.getBlue(), 140));
                    if (drawTool == DrawTool.RECT) {
                        g.fillRect(Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
                    } else {
                        g.setStroke(new BasicStroke(Math.max(2f, brushSize * (float) r.width / img.getWidth()),
                                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g.drawLine(x1, y1, x2, y2);
                    }
                }

                // 접는 선(테두리)
                boolean hasInk = faceHasInk(face);
                g.setColor(hasInk ? ACCENT_BLUE : new Color(0x6e, 0x76, 0x81));
                g.setStroke(new BasicStroke(hasInk ? 2f : 1.3f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                        10f, new float[]{5f, 3f}, 0f));
                g.drawRect(r.x, r.y, r.width, r.height);

                // 면 이름 및 치수 배지
                String tag = face.label + " (" + (int) fw + "×" + (int) fh + ")";
                g.setFont(getFont().deriveFont(Font.BOLD, 11f));
                FontMetrics fm = g.getFontMetrics();
                int tw = fm.stringWidth(tag) + 10;
                int th = fm.getHeight() + 2;
                g.setColor(hasInk ? new Color(0x09, 0x69, 0xda, 210) : new Color(0x30, 0x36, 0x3d, 195));
                g.fillRoundRect(r.x + 4, r.y + 4, Math.min(tw, r.width - 8), th, 6, 6);
                g.setColor(Color.WHITE);
                g.drawString(tag, r.x + 9, r.y + 4 + fm.getAscent());
            }

            g.dispose();
        }
    }

    // ------------------------------------------------------------------
    // 우측: 실시간 회전 가능한 3D 복셀 미리보기 (순수 Swing Graphics2D)
    // ------------------------------------------------------------------

    static final class VoxelPreview3D extends JPanel {
        private CustomShape shape;
        private double widthMm = 1000, depthMm = 600, heightMm = 800;
        private double yawDeg = -35;
        private double pitchDeg = 25;
        private int lastX, lastY;

        VoxelPreview3D() {
            setBackground(new Color(0x16, 0x1b, 0x22));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { lastX = e.getX(); lastY = e.getY(); }
                @Override public void mouseDragged(MouseEvent e) {
                    yawDeg += (e.getX() - lastX) * 0.7;
                    pitchDeg = Math.max(-80, Math.min(80, pitchDeg + (e.getY() - lastY) * 0.5));
                    lastX = e.getX();
                    lastY = e.getY();
                    repaint();
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        void setShape(CustomShape shape, double w, double d, double h) {
            this.shape = shape;
            this.widthMm = w;
            this.depthMm = d;
            this.heightMm = h;
            repaint();
        }

        private record FacePoly(double depth, double[] xs, double[] ys, Color color) {}

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            if (shape == null || shape.isEmpty()) {
                g.setColor(TEXT_MUTED);
                String msg = "표시할 3D 형상이 없습니다";
                FontMetrics fm = g.getFontMetrics();
                g.drawString(msg, (getWidth() - fm.stringWidth(msg)) / 2, getHeight() / 2);
                g.dispose();
                return;
            }

            double maxDim = Math.max(1.0, Math.max(widthMm, Math.max(depthMm, heightMm)));
            double scale = Math.min(getWidth(), getHeight()) * 0.58 / maxDim;
            double cx = getWidth() / 2.0;
            double cy = getHeight() / 2.0 + 10;

            double yaw = Math.toRadians(yawDeg);
            double pitch = Math.toRadians(pitchDeg);
            double cyaw = Math.cos(yaw), syaw = Math.sin(yaw);
            double cpitch = Math.cos(pitch), spitch = Math.sin(pitch);

            int nx = shape.getNx(), ny = shape.getNy(), nz = shape.getNz();
            double sx = widthMm / nx, sy = heightMm / ny, sz = depthMm / nz;
            double ox = -widthMm / 2.0, oy = -heightMm / 2.0, oz = -depthMm / 2.0;

            List<FacePoly> polys = new ArrayList<>();

            // 노출된 6방향 면 수집 후 Painter's Algorithm(깊이 정렬)으로 렌더링
            for (int iy = 0; iy < ny; iy++) {
                double y0 = oy + iy * sy, y1 = y0 + sy;
                for (int iz = 0; iz < nz; iz++) {
                    double z0 = oz + iz * sz, z1 = z0 + sz;
                    for (int ix = 0; ix < nx; ix++) {
                        if (!shape.isFilled(ix, iy, iz)) continue;
                        double x0 = ox + ix * sx, x1 = x0 + sx;
                        int rgb = shape.getRgb(ix, iy, iz);
                        Color base = new Color(rgb);

                        if (!shape.isFilled(ix, iy + 1, iz)) { // Top (+Y up in preview)
                            addPoly(polys, new double[][]{{x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}},
                                    shade(base, 1.08), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                        if (!shape.isFilled(ix, iy - 1, iz)) { // Bottom
                            addPoly(polys, new double[][]{{x0, y0, z1}, {x1, y0, z1}, {x1, y0, z0}, {x0, y0, z0}},
                                    shade(base, 0.55), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                        if (!shape.isFilled(ix, iy, iz + 1)) { // Front (+Z)
                            addPoly(polys, new double[][]{{x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}},
                                    shade(base, 0.94), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                        if (!shape.isFilled(ix, iy, iz - 1)) { // Back (-Z)
                            addPoly(polys, new double[][]{{x1, y0, z0}, {x0, y0, z0}, {x0, y1, z0}, {x1, y1, z0}},
                                    shade(base, 0.72), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                        if (!shape.isFilled(ix + 1, iy, iz)) { // Right (+X)
                            addPoly(polys, new double[][]{{x1, y0, z1}, {x1, y0, z0}, {x1, y1, z0}, {x1, y1, z1}},
                                    shade(base, 0.84), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                        if (!shape.isFilled(ix - 1, iy, iz)) { // Left (-X)
                            addPoly(polys, new double[][]{{x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}},
                                    shade(base, 0.78), cyaw, syaw, cpitch, spitch, scale, cx, cy);
                        }
                    }
                }
            }

            polys.sort(Comparator.comparingDouble(FacePoly::depth));
            for (FacePoly fp : polys) {
                Path2D.Double path = new Path2D.Double();
                path.moveTo(fp.xs[0], fp.ys[0]);
                for (int i = 1; i < 4; i++) path.lineTo(fp.xs[i], fp.ys[i]);
                path.closePath();
                g.setColor(fp.color);
                g.fill(path);
                g.setColor(new Color(0, 0, 0, 28));
                g.draw(path);
            }

            // 앞면(+Z) 방향 표시
            double[] fPt = project(0, oy, oz + depthMm + maxDim * 0.14, cyaw, syaw, cpitch, spitch, scale, cx, cy);
            g.setColor(ACCENT_BLUE);
            g.setFont(getFont().deriveFont(Font.BOLD, 11f));
            g.drawString("앞면", (int) fPt[0] - 12, (int) fPt[1]);

            g.dispose();
        }

        private void addPoly(List<FacePoly> out, double[][] pts, Color color,
                             double cyaw, double syaw, double cpitch, double spitch,
                             double scale, double cx, double cy) {
            double[] xs = new double[4];
            double[] ys = new double[4];
            double zSum = 0;
            for (int i = 0; i < 4; i++) {
                double[] p = project(pts[i][0], pts[i][1], pts[i][2], cyaw, syaw, cpitch, spitch, scale, cx, cy);
                xs[i] = p[0];
                ys[i] = p[1];
                zSum += p[2];
            }
            out.add(new FacePoly(zSum / 4.0, xs, ys, color));
        }

        private double[] project(double x, double y, double z,
                                 double cyaw, double syaw, double cpitch, double spitch,
                                 double scale, double cx, double cy) {
            double rx = x * cyaw + z * syaw;
            double rz = -x * syaw + z * cyaw;
            double ry = y * cpitch - rz * spitch;
            double rz2 = y * spitch + rz * cpitch;
            return new double[]{cx + rx * scale, cy - ry * scale, rz2};
        }

        private static Color shade(Color c, double factor) {
            int r = Math.min(255, Math.max(0, (int) Math.round(c.getRed() * factor)));
            int g = Math.min(255, Math.max(0, (int) Math.round(c.getGreen() * factor)));
            int b = Math.min(255, Math.max(0, (int) Math.round(c.getBlue() * factor)));
            return new Color(r, g, b);
        }
    }
}
