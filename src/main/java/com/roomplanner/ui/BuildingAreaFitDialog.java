package com.roomplanner.ui;

import com.roomplanner.service.AreaFit;
import com.roomplanner.service.BuildingRegistryClient;
import com.roomplanner.service.BuildingRegistryClient.ApiException;
import com.roomplanner.service.BuildingRegistryClient.Building;
import com.roomplanner.service.BuildingRegistryClient.FloorArea;
import com.roomplanner.service.BuildingRegistryClient.Lot;
import com.roomplanner.service.PlanFootprint;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.prefs.Preferences;

/**
 * 그려 둔 도면을 실제 건물의 면적에 맞춰 같은 비율로 키우거나 줄이는 창.
 *
 * <ol>
 *   <li>건축HUB(공공데이터포털)에서 지번으로 건물을 찾아 건축면적/층별 면적을 가져오거나, 면적을 직접 입력한다.</li>
 *   <li>현재 도면의 외곽 면적({@link PlanFootprint})과 비교해 배율을 미리 보여 준다.</li>
 *   <li>"크기 맞추기"를 누르면 {@link PlanEditor#scaleAll}로 적용한다 (실행 취소 가능).</li>
 * </ol>
 */
public class BuildingAreaFitDialog extends JDialog {

    private static final Color OK_COLOR = new Color(0x1a, 0x6b, 0x2c);
    private static final Color WARN_COLOR = new Color(0xb3, 0x6b, 0x00);
    private static final Color BAD_COLOR = new Color(0xc6, 0x28, 0x28);

    private final PlanEditor editor;
    private final Preferences prefs = Preferences.userNodeForPackage(BuildingAreaFitDialog.class);
    private BuildingRegistryClient client;

    private final JTextField legalCodeField = new JTextField(12);
    private final JTextField bunField = new JTextField(4);
    private final JTextField jiField = new JTextField(4);
    private final JCheckBox mountainBox = new JCheckBox("산");
    private final JButton searchBtn = new JButton("조회");
    private final JLabel keyStatus = new JLabel();
    private final JPasswordField keyField = new JPasswordField(24);
    private final JCheckBox saveKeyBox = new JCheckBox("이 컴퓨터에 저장 (config/api_keys.properties, Git 제외)");
    private final JPanel keyInputRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));

    private final DefaultTableModel tableModel = new DefaultTableModel(
            new String[]{"구분", "이름 / 주소", "주용도", "건축면적(㎡)", "연면적(㎡)", "층수(지상/지하)", "사용승인"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(tableModel);
    private final JTextArea searchStatus = statusArea();

    private final JRadioButton useArch = new JRadioButton("건축면적 (건물을 위에서 본 외곽 전체)");
    private final JRadioButton useFloor = new JRadioButton("층별 면적");
    private final JRadioButton useManual = new JRadioButton("직접 입력");
    private final JLabel archValue = new JLabel("—");
    private final JComboBox<String> floorCombo = new JComboBox<>();
    private final JSpinner manualSpinner = new JSpinner(new SpinnerNumberModel(100.0, 1.0, 1_000_000.0, 0.01));

    private final JLabel currentLabel = new JLabel();
    private final JTextArea previewText = statusArea();
    private final JButton applyBtn = new JButton("크기 맞추기");

    private List<Building> buildings = List.of();
    private List<FloorArea> floors = List.of();
    private PlanFootprint.Result footprint;

    public BuildingAreaFitDialog(Frame owner, PlanEditor editor) {
        super(owner, "건축물대장 면적으로 도면 크기 맞추기", true);
        this.editor = editor;
        this.client = createClientFromKnownKey();
        buildUi();
        loadLastInput();
        refreshFootprint();
        updateKeyUi();
        updatePreview();
        pack();
        setMinimumSize(new Dimension(760, 640));
        setSize(Math.max(getWidth(), 800), Math.max(getHeight(), 700));
        setLocationRelativeTo(owner);
    }

    /** 시험·주입용: 실제 통신 대신 다른 클라이언트를 쓰게 한다. */
    public void setClient(BuildingRegistryClient c) {
        this.client = c;
        updateKeyUi();
    }

    private static BuildingRegistryClient createClientFromKnownKey() {
        String key = BuildingRegistryClient.findKey();
        return key == null ? null : new BuildingRegistryClient(key);
    }

    // ------------------------------------------------------------------
    // 화면 구성
    // ------------------------------------------------------------------

    private void buildUi() {
        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBorder(new EmptyBorder(12, 14, 8, 14));

        JTextArea intro = statusArea();
        intro.setText("그려 둔 도면을 실제 건물의 면적에 맞게 같은 비율로 키우거나 줄입니다.\n"
                + "가로·세로를 같은 비율로 바꾸므로 도면 모양은 그대로이고, 문·창·가구의 크기와 벽 두께는 바뀌지 않습니다. "
                + "적용한 뒤에도 Ctrl+Z로 되돌릴 수 있습니다.");
        root.add(left(intro));
        root.add(Box.createVerticalStrut(8));

        root.add(buildSearchPanel());
        root.add(Box.createVerticalStrut(8));
        root.add(buildTargetPanel());
        root.add(Box.createVerticalStrut(8));
        root.add(buildPreviewPanel());

        JButton closeBtn = new JButton("닫기");
        closeBtn.setName("closeBtn");
        closeBtn.addActionListener(e -> dispose());
        applyBtn.setName("applyBtn");
        applyBtn.setFont(applyBtn.getFont().deriveFont(Font.BOLD));
        applyBtn.addActionListener(e -> applyScale());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 6));
        buttons.add(applyBtn);
        buttons.add(closeBtn);

        setLayout(new BorderLayout());
        add(new JScrollPane(root, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER), BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(searchBtn);
    }

    private JComponent buildSearchPanel() {
        JPanel p = titled("① 건물 찾기 (공공데이터포털 · 건축HUB 건축물대장)");
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        legalCodeField.setName("legalCode");
        bunField.setName("bun");
        jiField.setName("ji");
        searchBtn.setName("searchBtn");
        legalCodeField.setToolTipText("예: 1114010300 (서울특별시 중구 태평로1가). 시군구 5자리 + 법정동 5자리");
        searchBtn.addActionListener(e -> search());

        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row.add(new JLabel("법정동코드(10자리)"));
        row.add(legalCodeField);
        row.add(new JLabel("본번"));
        row.add(bunField);
        row.add(new JLabel("부번"));
        row.add(jiField);
        row.add(mountainBox);
        row.add(searchBtn);
        JButton findCode = new JButton("코드 찾기");
        findCode.setToolTipText("행정표준코드관리시스템(code.go.kr)을 브라우저로 엽니다");
        findCode.addActionListener(e -> openCodeSite());
        row.add(findCode);
        p.add(left(row));

        keyStatus.setBorder(new EmptyBorder(2, 6, 2, 0));
        p.add(left(keyStatus));
        keyField.setName("keyField");
        keyInputRow.add(new JLabel("인증키 입력"));
        keyInputRow.add(keyField);
        keyInputRow.add(saveKeyBox);
        p.add(left(keyInputRow));

        table.setName("buildingTable");
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(22);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) onBuildingSelected();
        });
        int[] widths = {70, 260, 90, 90, 80, 100, 80};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        JScrollPane sp = new JScrollPane(table);
        sp.setPreferredSize(new Dimension(700, 110));
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(Box.createVerticalStrut(4));
        p.add(sp);
        searchStatus.setName("searchStatus");
        p.add(left(searchStatus));
        return p;
    }

    private JComponent buildTargetPanel() {
        JPanel p = titled("② 맞출 면적 고르기");
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        ButtonGroup g = new ButtonGroup();
        g.add(useArch);
        g.add(useFloor);
        g.add(useManual);
        useArch.setSelected(true);
        useArch.setName("useArch");
        useFloor.setName("useFloor");
        useManual.setName("useManual");
        manualSpinner.setName("manualSpinner");
        floorCombo.setName("floorCombo");
        manualSpinner.setEditor(new JSpinner.NumberEditor(manualSpinner, "#,##0.00"));
        manualSpinner.setPreferredSize(new Dimension(150, manualSpinner.getPreferredSize().height));   // 큰 숫자도 안 잘리게
        floorCombo.setPrototypeDisplayValue("지상 10층 — 1,234.56㎡ (용도 3개 합산)");
        floorCombo.setEnabled(false);

        useArch.addActionListener(e -> onModeChanged());
        useFloor.addActionListener(e -> onModeChanged());
        useManual.addActionListener(e -> onModeChanged());
        floorCombo.addActionListener(e -> updatePreview());
        manualSpinner.addChangeListener(e -> updatePreview());

        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
        r1.add(useArch);
        r1.add(archValue);
        JPanel r2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
        r2.add(useFloor);
        r2.add(floorCombo);
        JPanel r3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1));
        r3.add(useManual);
        r3.add(manualSpinner);
        r3.add(new JLabel("㎡"));
        p.add(left(r1));
        p.add(left(r2));
        p.add(left(r3));

        JTextArea help = statusArea();
        help.setText("건축면적은 건물을 위에서 내려다봤을 때 외벽 중심선으로 둘러싼 넓이입니다. 건물 전체 외곽(예: 단독주택)을 그렸으면 건축면적, "
                + "한 층만 그렸으면 층별 면적, 아파트 한 세대처럼 건물의 일부만 그렸으면 직접 입력(전용면적 등)을 고르세요.");
        help.setForeground(Color.GRAY);
        p.add(Box.createVerticalStrut(4));
        p.add(left(help));
        return p;
    }

    private JComponent buildPreviewPanel() {
        JPanel p = titled("③ 적용 미리보기");
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        currentLabel.setName("currentLabel");
        previewText.setName("previewText");
        p.add(left(currentLabel));
        p.add(Box.createVerticalStrut(2));
        p.add(left(previewText));
        return p;
    }

    private static JPanel titled(String title) {
        JPanel p = new JPanel();
        p.setBorder(BorderFactory.createTitledBorder(title));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static JTextArea statusArea() {
        JTextArea a = new JTextArea(2, 60);
        a.setEditable(false);
        a.setFocusable(false);
        a.setOpaque(false);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setBorder(new EmptyBorder(2, 6, 2, 6));
        return a;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    // ------------------------------------------------------------------
    // 동작
    // ------------------------------------------------------------------

    private void updateKeyUi() {
        String source = BuildingRegistryClient.keySource();
        boolean hasKey = client != null;
        keyInputRow.setVisible(!hasKey);
        if (hasKey) {
            keyStatus.setText("인증키: " + (source != null ? source + " 에서 읽음" : "사용 중") + "  (화면에는 표시하지 않습니다)");
            keyStatus.setForeground(OK_COLOR);
        } else {
            keyStatus.setText("인증키가 없습니다. 아래에 입력하거나 환경변수 " + BuildingRegistryClient.KEY_ENV
                    + " 를 설정하세요. (건물 조회 없이 '직접 입력'은 키 없이도 됩니다)");
            keyStatus.setForeground(WARN_COLOR);
        }
        revalidate();
        repaint();
    }

    private void openCodeSite() {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create("https://www.code.go.kr"));
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // 아래 안내로 대신한다
        }
        JOptionPane.showMessageDialog(this, "브라우저를 열 수 없습니다.\n행정표준코드관리시스템(www.code.go.kr)에서 '법정동코드'를 찾아 10자리를 입력하세요.");
    }

    private void search() {
        Lot lot;
        try {
            lot = Lot.of(legalCodeField.getText(), bunField.getText(), jiField.getText(), mountainBox.isSelected());
        } catch (IllegalArgumentException ex) {
            setStatus(ex.getMessage(), BAD_COLOR);
            return;
        }
        if (client == null) {
            String typed = new String(keyField.getPassword()).trim();
            if (typed.isEmpty()) {
                setStatus("인증키를 입력해 주세요.", BAD_COLOR);
                return;
            }
            client = new BuildingRegistryClient(BuildingRegistryClient.normalizeKey(typed));
            if (saveKeyBox.isSelected()) {
                try {
                    BuildingRegistryClient.saveKey(typed);
                } catch (IOException ex) {
                    setStatus("키를 파일에 저장하지 못했습니다: " + ex.getMessage(), WARN_COLOR);
                }
            }
            keyField.setText("");
            updateKeyUi();
        }
        saveLastInput();
        searchBtn.setEnabled(false);
        setStatus("건축HUB에 조회하는 중...", Color.DARK_GRAY);
        final BuildingRegistryClient c = client;
        new SwingWorker<List<Building>, Void>() {
            @Override protected List<Building> doInBackground() throws Exception {
                return c.findBuildings(lot);
            }

            @Override protected void done() {
                searchBtn.setEnabled(true);
                try {
                    showBuildings(get());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    showBuildings(List.of());
                    setStatus(cause instanceof ApiException ? cause.getMessage() : "조회에 실패했습니다: " + cause, BAD_COLOR);
                }
            }
        }.execute();
    }

    private void showBuildings(List<Building> list) {
        buildings = list;
        tableModel.setRowCount(0);
        for (Building b : list) {
            tableModel.addRow(new Object[]{
                    b.kind().isEmpty() ? "-" : b.kind(),
                    b.displayName(),
                    b.mainPurpose(),
                    String.format("%,.2f", b.archAreaM2()),
                    String.format("%,.2f", b.totAreaM2()),
                    b.groundFloors() + " / " + b.undergroundFloors(),
                    formatDate(b.approvalDate())});
        }
        floors = List.of();
        floorCombo.removeAllItems();
        if (list.isEmpty()) {
            archValue.setText("—");
            setStatus("해당 지번에서 건물을 찾지 못했습니다. 법정동코드, 본번, 부번을 확인하세요.", WARN_COLOR);
        } else {
            setStatus(list.size() + "개 건물을 찾았습니다." + (list.size() > 1 ? " 도면에 맞는 건물을 목록에서 고르세요." : ""), OK_COLOR);
            // 건축면적이 적혀 있는 첫 건물(보통 주건축물)을 미리 고른다. 대장에 건축면적이 0으로 된 건물도 실제로 있다.
            int first = 0;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).archAreaM2() > 0) {
                    first = i;
                    break;
                }
            }
            table.setRowSelectionInterval(first, first);
        }
        updatePreview();
    }

    private static String formatDate(String d) {
        return d.length() >= 8 && d.substring(0, 8).matches("\\d{8}")
                ? d.substring(0, 4) + "-" + d.substring(4, 6) + "-" + d.substring(6, 8) : d;
    }

    private Building selectedBuilding() {
        int row = table.getSelectedRow();
        return (row >= 0 && row < buildings.size()) ? buildings.get(row) : null;
    }

    private void onBuildingSelected() {
        Building b = selectedBuilding();
        archValue.setText(b == null ? "—" : String.format("%,.2f ㎡", b.archAreaM2()));
        archValue.revalidate();   // 글자 길이가 바뀌었으니 라벨 폭을 다시 계산해야 '㎡'가 잘리지 않는다
        archValue.repaint();
        floors = List.of();
        floorCombo.removeAllItems();
        updatePreview();
        if (b == null || client == null || buildings.isEmpty()) return;
        // 층별 면적은 한 번 더 조회해야 해서, 건물을 고른 뒤 뒤에서 받아 둔다
        Lot lot;
        try {
            lot = Lot.of(legalCodeField.getText(), bunField.getText(), jiField.getText(), mountainBox.isSelected());
        } catch (IllegalArgumentException ex) {
            return;
        }
        final BuildingRegistryClient c = client;
        final String pk = b.registryPk();
        new SwingWorker<List<FloorArea>, Void>() {
            @Override protected List<FloorArea> doInBackground() throws Exception {
                return c.findFloorAreas(lot, pk);
            }

            @Override protected void done() {
                if (selectedBuilding() == null || !selectedBuilding().registryPk().equals(pk)) return;   // 그 사이 다른 건물을 골랐으면 버린다
                try {
                    floors = get();
                    floorCombo.removeAllItems();
                    for (FloorArea f : floors) {
                        floorCombo.addItem(f.label() + String.format(" — %,.2f㎡", f.areaM2()) + (f.useCount() > 1 ? " (용도 " + f.useCount() + "개 합산)" : ""));
                    }
                    if (!floors.isEmpty()) floorCombo.setSelectedIndex(floors.stream().filter(f -> f.zone().equals("지상")).findFirst().map(floors::indexOf).orElse(0));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ex) {
                    floors = List.of();
                }
                updatePreview();
            }
        }.execute();
    }

    private void onModeChanged() {
        floorCombo.setEnabled(useFloor.isSelected());
        manualSpinner.setEnabled(useManual.isSelected());
        updatePreview();
    }

    /** 지금 고른 방식의 기준 면적(㎡). 정해지지 않았으면 0. */
    private double targetAreaM2() {
        if (useManual.isSelected()) return ((Number) manualSpinner.getValue()).doubleValue();
        if (useFloor.isSelected()) {
            int i = floorCombo.getSelectedIndex();
            return (i >= 0 && i < floors.size()) ? floors.get(i).areaM2() : 0;
        }
        Building b = selectedBuilding();
        return b == null ? 0 : b.archAreaM2();
    }

    private void refreshFootprint() {
        footprint = PlanFootprint.measure(editor.getPlan());
        currentLabel.setText(footprint.isValid()
                ? String.format("현재 도면의 외곽 면적: %,.2f ㎡   (%s 기준)", footprint.areaM2(), footprint.source().label
                        + (footprint.source() == PlanFootprint.Source.ROOMS ? " " + footprint.roomCount() + "개" : ""))
                : "현재 도면의 외곽 면적: 계산할 수 없음");
    }

    private void updatePreview() {
        AreaFit.Preview pv = AreaFit.preview(footprint == null ? 0 : footprint.areaMm2(), targetAreaM2());
        String text = pv.message();
        Color color = switch (pv.level()) {
            case OK -> OK_COLOR;
            case WARN -> WARN_COLOR;
            case BAD -> BAD_COLOR;
            case INVALID -> Color.GRAY;
        };
        Building b = selectedBuilding();
        if (pv.level() == AreaFit.Level.INVALID && useArch.isSelected() && b != null && !(b.archAreaM2() > 0)
                && footprint != null && footprint.isValid()) {
            // 건축물대장에 건축면적이 0(미기재)인 건물: 이유를 알려 주고 다른 기준을 고르게 한다
            text = "이 건물은 건축물대장에 건축면적이 기록되어 있지 않습니다 (0㎡). '층별 면적'을 고르거나 '직접 입력'을 쓰세요.";
            color = WARN_COLOR;
        }
        previewText.setText(text);
        previewText.setForeground(color);
        applyBtn.setEnabled(pv.canApply());
    }

    private void applyScale() {
        refreshFootprint();
        AreaFit.Preview pv = AreaFit.preview(footprint.areaMm2(), targetAreaM2());
        if (!pv.canApply()) {
            updatePreview();
            return;
        }
        if (pv.level() == AreaFit.Level.BAD) {
            int ok = JOptionPane.showConfirmDialog(this,
                    pv.message() + "\n\n그래도 적용할까요? (적용 후 Ctrl+Z로 되돌릴 수 있습니다)",
                    "배율 확인", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return;
        }
        editor.scaleAll(pv.lengthFactor());
        refreshFootprint();
        updatePreview();
        previewText.setText(String.format("적용했습니다: 길이 ×%.3f. 이제 도면 외곽 면적은 %,.2f㎡ 입니다. 마음에 안 들면 도면 화면에서 Ctrl+Z로 되돌리세요.",
                pv.lengthFactor(), footprint.areaM2()));
        previewText.setForeground(OK_COLOR);
    }

    private void setStatus(String text, Color color) {
        searchStatus.setText(text);
        searchStatus.setForeground(color);
    }

    // ------------------------------------------------------------------
    // 마지막 입력 기억 (지번만. 인증키는 여기에 저장하지 않는다)
    // ------------------------------------------------------------------

    private void loadLastInput() {
        try {
            legalCodeField.setText(prefs.get("legalCode", ""));
            bunField.setText(prefs.get("bun", ""));
            jiField.setText(prefs.get("ji", ""));
        } catch (RuntimeException ignored) {
            // 설정 저장소를 못 읽어도 동작에는 지장이 없다
        }
    }

    private void saveLastInput() {
        try {
            prefs.put("legalCode", legalCodeField.getText().trim());
            prefs.put("bun", bunField.getText().trim());
            prefs.put("ji", jiField.getText().trim());
        } catch (RuntimeException ignored) {
            // 저장 실패는 무시
        }
    }
}
