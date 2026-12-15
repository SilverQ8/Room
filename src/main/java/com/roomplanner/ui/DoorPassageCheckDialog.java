package com.roomplanner.ui;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.service.DoorPassageChecker;
import com.roomplanner.service.DoorPassageChecker.CheckResult;
import com.roomplanner.service.DoorPassageChecker.PoseResult;
import com.roomplanner.service.DoorPassageChecker.RouteResult;
import com.roomplanner.service.DoorPassageChecker.Status;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * 도면에 배치된 가구들이 선택한 문을 통과할 수 있는지 여부를 즉시 판정하여 보여주는 다이얼로그.
 */
public class DoorPassageCheckDialog extends JDialog {

    private static final Color BG_DARK = new Color(0x1a, 0x1e, 0x24);
    private static final Color PANEL_BG = new Color(0x22, 0x27, 0x30);
    private static final Color CARD_BG = new Color(0x16, 0x1b, 0x22);
    private static final Color BORDER_COLOR = new Color(0x3d, 0x44, 0x4d);
    private static final Color TEXT_LIGHT = new Color(0xe6, 0xed, 0xf3);
    private static final Color TEXT_MUTED = new Color(0x8b, 0x94, 0x9e);
    private static final Color ACCENT_BLUE = new Color(0x58, 0xa6, 0xff);
    private static final Color COLOR_PASS = new Color(0x3f, 0xb9, 0x50);
    private static final Color COLOR_WARN = new Color(0xd2, 0x99, 0x22);
    private static final Color COLOR_FAIL = new Color(0xf8, 0x51, 0x49);

    private final List<Furniture> furnitures;
    private final List<Opening> doors;
    private final Plan plan;
    private final DoorPassageChecker checker = new DoorPassageChecker();

    private final JComboBox<String> doorCombo = new JComboBox<>();
    private final ResultTableModel tableModel = new ResultTableModel();
    private final JTable resultTable = new JTable(tableModel);

    private final JLabel detailBadgeLbl = new JLabel();
    private final JLabel detailSummaryLbl = new JLabel();
    private final JLabel detailRecLbl = new JLabel();
    private final JPanel posesPanel = new JPanel();

    private final JPanel rootPanel = new JPanel(new BorderLayout());
    private final boolean embedded;
    private final BiConsumer<Furniture, Opening> onSimulateSelected;
    private final Runnable onBackToEditor;

    private List<CheckResult> currentResults = new ArrayList<>();

    public DoorPassageCheckDialog(JFrame parent, Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                  Furniture preselectedFurniture, Opening preselectedDoor) {
        this(parent, plan, furnitures, doors, preselectedFurniture, preselectedDoor, false, null, null);
    }

    public static DoorPassageCheckDialog createEmbedded(Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                                        Furniture preselectedFurniture, Opening preselectedDoor,
                                                        BiConsumer<Furniture, Opening> onSimulateSelected,
                                                        Runnable onBackToEditor) {
        return new DoorPassageCheckDialog(null, plan, furnitures, doors, preselectedFurniture, preselectedDoor,
                true, onSimulateSelected, onBackToEditor);
    }

    private DoorPassageCheckDialog(JFrame parent, Plan plan, List<Furniture> furnitures, List<Opening> doors,
                                   Furniture preselectedFurniture, Opening preselectedDoor,
                                   boolean embedded, BiConsumer<Furniture, Opening> onSimulateSelected,
                                   Runnable onBackToEditor) {
        super(parent, "가구 문 통과 가능 여부 판정", !embedded);
        this.plan = plan;
        this.furnitures = furnitures;
        this.doors = doors;
        this.embedded = embedded;
        this.onSimulateSelected = onSimulateSelected;
        this.onBackToEditor = onBackToEditor;

        rootPanel.setBackground(BG_DARK);
        rootPanel.add(buildHeaderPanel(preselectedDoor), BorderLayout.NORTH);
        rootPanel.add(buildCenterPanel(), BorderLayout.CENTER);
        rootPanel.add(buildBottomBar(), BorderLayout.SOUTH);

        if (!embedded) {
            setSize(900, 640);
            setMinimumSize(new Dimension(760, 520));
            setLocationRelativeTo(parent);
            setContentPane(rootPanel);
        }

        if (embedded && onSimulateSelected != null) {
            resultTable.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                        onSimulateSelected.accept(getSelectedFurniture(), getSelectedFocusDoor());
                    }
                }
            });
        }

        evaluateAll();

        // 에디터에서 선택한 가구가 있으면 해당 행 자동 선택
        int initialRow = 0;
        if (preselectedFurniture != null) {
            for (int i = 0; i < furnitures.size(); i++) {
                if (furnitures.get(i) == preselectedFurniture) {
                    initialRow = i;
                    break;
                }
            }
        }
        if (!currentResults.isEmpty()) {
            resultTable.setRowSelectionInterval(initialRow, initialRow);
            updateDetailPanel(currentResults.get(initialRow));
        }
    }

    public JPanel getRootPanel() {
        return rootPanel;
    }

    public Furniture getSelectedFurniture() {
        int row = resultTable.getSelectedRow();
        if (row >= 0 && row < currentResults.size()) {
            return currentResults.get(row).furniture();
        }
        return furnitures.isEmpty() ? null : furnitures.get(0);
    }

    public Opening getSelectedFocusDoor() {
        int row = resultTable.getSelectedRow();
        if (row >= 0 && row < currentResults.size() && currentResults.get(row).door() != null) {
            return currentResults.get(row).door();
        }
        return doors.isEmpty() ? null : doors.get(0);
    }

    private JPanel buildHeaderPanel(Opening preselectedDoor) {
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setBackground(PANEL_BG);
        header.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR),
                new EmptyBorder(14, 18, 14, 18)
        ));

        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);

        JLabel titleLbl = new JLabel("가구 문 통과 가능 여부 전체 판정표");
        titleLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 16));
        titleLbl.setForeground(ACCENT_BLUE);

        JLabel subLbl = new JLabel("가구의 3차원 크기와 문 규격을 대조합니다. 기본은 바깥에서 가구가 놓인 방까지 지나는 모든 문을 검사합니다.");
        subLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        subLbl.setForeground(TEXT_MUTED);

        titleBox.add(titleLbl);
        titleBox.add(Box.createVerticalStrut(3));
        titleBox.add(subLbl);

        JPanel doorSelectPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        doorSelectPanel.setOpaque(false);

        JLabel doorLbl = new JLabel("기준 문:");
        doorLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        doorLbl.setForeground(TEXT_LIGHT);

        doorCombo.addItem("경로 전체 (바깥 → 방, 지나는 문 모두)");
        for (int i = 0; i < doors.size(); i++) {
            Opening d = doors.get(i);
            doorCombo.addItem(String.format("문 #%d만 (폭 %.0f cm × 높이 %.0f cm)", i + 1, d.width() / 10.0, d.height() / 10.0));
        }
        doorCombo.setSelectedIndex(0);   // 기본은 경로 전체
        doorCombo.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        doorCombo.setBackground(Color.WHITE);
        doorCombo.setForeground(new Color(0x1f, 0x23, 0x28));
        doorCombo.addActionListener(e -> evaluateAll());

        doorSelectPanel.add(doorLbl);
        doorSelectPanel.add(doorCombo);

        header.add(titleBox, BorderLayout.WEST);
        header.add(doorSelectPanel, BorderLayout.EAST);
        return header;
    }

    private JPanel buildCenterPanel() {
        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setBackground(BG_DARK);
        center.setBorder(new EmptyBorder(14, 18, 10, 18));

        // 상단: 전체 가구 판정 테이블
        resultTable.setBackground(CARD_BG);
        resultTable.setForeground(TEXT_LIGHT);
        resultTable.setSelectionBackground(new Color(0x26, 0x4f, 0x78));
        resultTable.setSelectionForeground(Color.WHITE);
        resultTable.setGridColor(BORDER_COLOR);
        resultTable.setRowHeight(34);
        resultTable.setFont(new Font("Malgun Gothic", Font.PLAIN, 13));
        resultTable.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                lbl.setBackground(PANEL_BG);
                lbl.setForeground(TEXT_LIGHT);
                lbl.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
                lbl.setHorizontalAlignment(SwingConstants.CENTER);
                lbl.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 1, BORDER_COLOR),
                        new EmptyBorder(6, 8, 6, 8)
                ));
                lbl.setOpaque(true);
                return lbl;
            }
        });
        resultTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        resultTable.getColumnModel().getColumn(0).setPreferredWidth(180);
        resultTable.getColumnModel().getColumn(1).setPreferredWidth(160);
        resultTable.getColumnModel().getColumn(2).setPreferredWidth(150);
        resultTable.getColumnModel().getColumn(3).setPreferredWidth(350);

        // 판정 컬럼 컬러 렌더러
        resultTable.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                lbl.setHorizontalAlignment(SwingConstants.CENTER);
                lbl.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
                if (row < currentResults.size()) {
                    Status st = currentResults.get(row).status();
                    if (!isSelected) {
                        lbl.setForeground(colorForStatus(st));
                    }
                }
                return lbl;
            }
        });

        resultTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int row = resultTable.getSelectedRow();
                if (row >= 0 && row < currentResults.size()) {
                    updateDetailPanel(currentResults.get(row));
                }
            }
        });

        JScrollPane tableScroll = new JScrollPane(resultTable);
        tableScroll.getViewport().setBackground(CARD_BG);
        tableScroll.setBorder(new LineBorder(BORDER_COLOR));
        tableScroll.setPreferredSize(new Dimension(0, embedded ? 265 : 235));

        // 하단: 선택된 가구 상세 판정 카드
        JPanel detailCard = new JPanel(new BorderLayout(0, 10));
        detailCard.setBackground(PANEL_BG);
        detailCard.setBorder(new CompoundBorder(
                new LineBorder(BORDER_COLOR),
                new EmptyBorder(14, 16, 14, 16)
        ));

        JPanel detailHeader = new JPanel(new BorderLayout(10, 4));
        detailHeader.setOpaque(false);

        JPanel topRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        topRow.setOpaque(false);

        detailBadgeLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 13));
        detailBadgeLbl.setOpaque(true);
        detailBadgeLbl.setBorder(new EmptyBorder(4, 10, 4, 10));

        detailSummaryLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 15));
        detailSummaryLbl.setForeground(TEXT_LIGHT);

        topRow.add(detailBadgeLbl);
        topRow.add(detailSummaryLbl);

        detailRecLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
        detailRecLbl.setForeground(TEXT_MUTED);
        detailRecLbl.setBorder(new EmptyBorder(4, 2, 0, 0));

        detailHeader.add(topRow, BorderLayout.NORTH);
        detailHeader.add(detailRecLbl, BorderLayout.CENTER);

        posesPanel.setLayout(new BoxLayout(posesPanel, BoxLayout.Y_AXIS));
        posesPanel.setOpaque(false);

        JScrollPane posesScroll = new JScrollPane(posesPanel);
        posesScroll.setOpaque(false);
        posesScroll.getViewport().setOpaque(false);
        posesScroll.setBorder(null);

        detailCard.add(detailHeader, BorderLayout.NORTH);
        detailCard.add(posesScroll, BorderLayout.CENTER);

        center.add(tableScroll, BorderLayout.NORTH);
        center.add(detailCard, BorderLayout.CENTER);
        return center;
    }

    private JPanel buildBottomBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        bar.setBackground(PANEL_BG);
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR));

        if (embedded) {
            if (onSimulateSelected != null) {
                JButton simBtn = createDarkButton("선택 가구 시뮬레이션 보기", new Color(0x23, 0x5c, 0x3b), Color.WHITE, 176);
                simBtn.addActionListener(e -> onSimulateSelected.accept(getSelectedFurniture(), getSelectedFocusDoor()));
                bar.add(simBtn);
            }
            if (onBackToEditor != null) {
                JButton backBtn = createDarkButton("닫기", new Color(0x38, 0x42, 0x50), TEXT_LIGHT, 90);
                backBtn.addActionListener(e -> onBackToEditor.run());
                bar.add(backBtn);
            }
            return bar;
        }

        JButton closeBtn = createDarkButton("닫기", new Color(0x38, 0x42, 0x50), TEXT_LIGHT, 90);
        closeBtn.addActionListener(e -> dispose());

        bar.add(closeBtn);
        return bar;
    }

    private JButton createDarkButton(String text, Color bg, Color fg, int width) {
        JButton btn = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill = getModel().isPressed() ? bg.darker() : getModel().isRollover() ? bg.brighter() : bg;
                g.setColor(fill);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g.setColor(BORDER_COLOR);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                g.dispose();
                super.paintComponent(g0);
            }
        };
        btn.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
        btn.setForeground(fg);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setRolloverEnabled(true);
        btn.setPreferredSize(new Dimension(width, 32));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return btn;
    }

    private void evaluateAll() {
        int comboIdx = doorCombo.getSelectedIndex();
        if (comboIdx < 0 || comboIdx > doors.size()) return;

        int prevSelected = resultTable.getSelectedRow();
        currentResults = new ArrayList<>();
        for (Furniture f : furnitures) {
            currentResults.add(comboIdx == 0 ? routeResult(f) : checker.check(f, doors.get(comboIdx - 1)));
        }
        tableModel.fireTableDataChanged();

        if (!currentResults.isEmpty()) {
            int row = (prevSelected >= 0 && prevSelected < currentResults.size()) ? prevSelected : 0;
            resultTable.setRowSelectionInterval(row, row);
            updateDetailPanel(currentResults.get(row));
        }
    }

    /** 경로 전체 검사 결과를 표/상세 카드가 쓰는 CheckResult 모양으로 바꾼다. 문 하나가 한 줄이다. */
    private CheckResult routeResult(Furniture f) {
        RouteResult r = checker.checkRoute(plan, f);
        List<PoseResult> rows = new ArrayList<>();
        Opening focus = null;
        Opening warnFocus = null;
        for (int i = 0; i < r.doors().size(); i++) {
            Opening o = r.doors().get(i);
            CheckResult c = r.perDoor().get(i);
            if (focus == null && c.status() == Status.FAIL) focus = o;
            if (warnFocus == null && c.status() == Status.WARN) warnFocus = o;
            int number = doors.indexOf(o) + 1;
            double marginMm = c.status() == Status.WARN ? 0 : DoorPassageChecker.NARROW_MARGIN_MM;
            rows.add(new PoseResult(
                    String.format("%d번째 문 (문 #%d, 폭 %.0f × 높이 %.0f cm)", i + 1, number, o.width() / 10.0, o.height() / 10.0),
                    c.status() != Status.FAIL, o.width(), o.height(), marginMm, 0, c.summary()));
        }
        if (focus == null) focus = warnFocus;
        if (focus == null && !r.doors().isEmpty()) focus = r.doors().get(r.doors().size() - 1);
        return new CheckResult(f, focus, r.status(), r.summary(), r.recommendation(), rows);
    }

    private void updateDetailPanel(CheckResult res) {
        Color stColor = colorForStatus(res.status());
        detailBadgeLbl.setText(badgeText(res.status()));
        detailBadgeLbl.setBackground(new Color(stColor.getRed(), stColor.getGreen(), stColor.getBlue(), 40));
        detailBadgeLbl.setForeground(stColor);

        detailSummaryLbl.setText(res.summary());
        detailRecLbl.setText(res.recommendation());

        posesPanel.removeAll();
        for (PoseResult pose : res.poses()) {
            JPanel row = new JPanel(new BorderLayout(10, 0));
            row.setBackground(CARD_BG);
            row.setBorder(new CompoundBorder(
                    new LineBorder(BORDER_COLOR),
                    new EmptyBorder(8, 12, 8, 12)
            ));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));

            boolean narrowWarn = pose.pass() && pose.marginWidthMm() < DoorPassageChecker.NARROW_MARGIN_MM;
            JLabel statusIcon = new JLabel(!pose.pass() ? "FAIL" : narrowWarn ? "WARN" : "PASS");
            statusIcon.setFont(new Font("Malgun Gothic", Font.BOLD, 11));
            statusIcon.setForeground(!pose.pass() ? COLOR_FAIL : narrowWarn ? COLOR_WARN : COLOR_PASS);
            statusIcon.setPreferredSize(new Dimension(42, 20));

            JLabel nameLbl = new JLabel(pose.poseName());
            nameLbl.setFont(new Font("Malgun Gothic", Font.BOLD, 12));
            nameLbl.setForeground(TEXT_LIGHT);

            JLabel noteLbl = new JLabel(pose.note());
            noteLbl.setFont(new Font("Malgun Gothic", Font.PLAIN, 12));
            noteLbl.setForeground(pose.pass() ? TEXT_LIGHT : TEXT_MUTED);

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            left.setOpaque(false);
            left.add(statusIcon);
            left.add(nameLbl);

            row.add(left, BorderLayout.WEST);
            row.add(noteLbl, BorderLayout.EAST);

            posesPanel.add(row);
            posesPanel.add(Box.createVerticalStrut(6));
        }
        posesPanel.revalidate();
        posesPanel.repaint();
    }

    private Color colorForStatus(Status st) {
        return switch (st) {
            case PASS -> COLOR_PASS;
            case WARN -> COLOR_WARN;
            case FAIL -> COLOR_FAIL;
        };
    }

    private String badgeText(Status st) {
        return switch (st) {
            case PASS -> "통과 가능";
            case WARN -> "여유 좁음";
            case FAIL -> "통과 불가";
        };
    }

    private class ResultTableModel extends AbstractTableModel {
        private final String[] cols = {"가구", "규격 (가로×세로×높이)", "판정", "판정 요약"};

        @Override public int getRowCount() { return currentResults.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int col) { return cols[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            CheckResult r = currentResults.get(row);
            Furniture f = r.furniture();
            return switch (col) {
                case 0 -> f.getName() != null ? f.getName() : f.getType().label;
                case 1 -> String.format("%.0f × %.0f × %.0f cm",
                        f.getWidth() / 10.0, f.getDepth() / 10.0, f.getHeight() / 10.0);
                case 2 -> r.status().label;
                case 3 -> r.summary();
                default -> "";
            };
        }
    }
}
