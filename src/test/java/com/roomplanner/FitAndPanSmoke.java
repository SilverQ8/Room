package com.roomplanner;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;
import com.roomplanner.service.BuildingRegistryClient;
import com.roomplanner.service.PlanFootprint;
import com.roomplanner.ui.BuildingAreaFitDialog;
import com.roomplanner.ui.MainFrame;
import com.roomplanner.ui.PlanEditor;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * 화면이 필요한 검사 두 가지:
 * (1) 우클릭 드래그로 2D 화면이 이동하고, 휠(가운데) 버튼으로는 이동하지 않으며, 끌지 않은 우클릭은 예전처럼 동작한다.
 * (2) "건축물대장 면적으로 크기 맞추기" 창이 (가짜 건축HUB 응답으로) 조회 → 선택 → 미리보기 → 적용 → 실행 취소까지 동작한다.
 * 사용법: java ... com.roomplanner.FitAndPanSmoke [캡처 폴더]
 */
public class FitAndPanSmoke {
    private static int failures = 0;
    /** BuildingAreaFitDialog가 "마지막 입력"으로 저장하는 설정 키. */
    private static final String[] PREF_KEYS = {"legalCode", "bun", "ji"};

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "smoke-out");
        Files.createDirectories(out);

        SwingUtilities.invokeAndWait(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) { }
            com.roomplanner.ui.UiFonts.install();
        });
        MainFrame[] holder = new MainFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = new MainFrame();
            holder[0].setVisible(true);
        });
        MainFrame frame = holder[0];
        PlanEditor ed = frame.getEditor();
        Thread.sleep(1200);

        // 면적 창은 "마지막에 조회한 지번"을 사용자 설정에 저장한다. 시험이 그 값을 덮어쓰고 가지 않도록 끝나면 되돌린다.
        Preferences prefs = Preferences.userNodeForPackage(BuildingAreaFitDialog.class);
        String[] savedPrefs = new String[PREF_KEYS.length];
        for (int i = 0; i < PREF_KEYS.length; i++) savedPrefs[i] = prefs.get(PREF_KEYS[i], null);
        try {
            panChecks(ed);
            traceChecks(ed);
            toolbarChecks(frame, out);
            dialogChecks(frame, ed, out);
            zeroAreaChecks(frame, ed);
        } finally {
            for (int i = 0; i < PREF_KEYS.length; i++) {
                if (savedPrefs[i] == null) prefs.remove(PREF_KEYS[i]); else prefs.put(PREF_KEYS[i], savedPrefs[i]);
            }
            try {
                prefs.flush();
            } catch (BackingStoreException ignored) {
                // 복원 실패는 시험 결과와 무관
            }
        }

        System.out.println(failures == 0 ? "\n화면 검사 통과 (캡처: " + out.toAbsolutePath() + ")" : "\n실패 " + failures + "건");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------
    // 우클릭 드래그 이동
    // ------------------------------------------------------------------

    private static void panChecks(PlanEditor ed) throws Exception {
        on(() -> {
            ed.setPlan(com.roomplanner.model.SamplePlan.create());
            ed.setTool(PlanEditor.Tool.SELECT);
        });
        double sc = field(ed, "scale");
        double x0 = field(ed, "offX"), y0 = field(ed, "offY");

        drag(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 300, 300, 360, 340);
        check("우클릭 드래그: 화면이 끈 만큼 이동 (x)", near(field(ed, "offX"), x0 - 60 / sc));
        check("우클릭 드래그: 화면이 끈 만큼 이동 (y)", near(field(ed, "offY"), y0 - 40 / sc));

        double x1 = field(ed, "offX"), y1 = field(ed, "offY");
        drag(ed, MouseEvent.BUTTON2, MouseEvent.BUTTON2_DOWN_MASK, 300, 300, 380, 360);
        check("휠(가운데) 버튼 드래그: 이동하지 않음", near(field(ed, "offX"), x1) && near(field(ed, "offY"), y1));

        drag(ed, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK, 40, 40, 90, 90);   // 빈 곳을 왼쪽으로 끌기
        check("왼쪽 버튼 드래그(빈 곳): 이동하지 않음", near(field(ed, "offX"), x1) && near(field(ed, "offY"), y1));

        // 끌지 않고 우클릭만 하면 예전처럼 선택이 풀린다
        Wall someWall = ed.getPlan().getWalls().get(0);
        on(() -> ed.setSelected(someWall));
        drag(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 500, 500, 502, 501);   // 2px: 손 떨림
        check("우클릭(손 떨림 2px): 화면은 안 움직이고", near(field(ed, "offX"), x1) && near(field(ed, "offY"), y1));
        check("우클릭(손 떨림 2px): 선택이 풀림 (기존 우클릭 동작)", ed.getSelected() == null);

        // 끌어서 이동했으면 뗄 때 우클릭 동작(선택 해제)은 하지 않는다
        on(() -> ed.setSelected(someWall));
        drag(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 500, 500, 560, 520);
        check("우클릭 드래그 후: 선택이 그대로 남음", ed.getSelected() == someWall);

        // 벽 그리기 중 우클릭 = 그리기 종료
        on(() -> {
            ed.setSelected(null);
            ed.setTool(PlanEditor.Tool.WALL);
        });
        click(ed, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK, 400, 400);
        check("벽 그리기: 왼쪽 클릭으로 시작점 1개", ((List<?>) fieldObj(ed, "chain")).size() == 1);
        click(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 400, 400);
        check("벽 그리기: 우클릭하면 그리기 종료", ((List<?>) fieldObj(ed, "chain")).isEmpty());
        on(() -> ed.setTool(PlanEditor.Tool.WALL));
        click(ed, MouseEvent.BUTTON1, MouseEvent.BUTTON1_DOWN_MASK, 400, 400);
        drag(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 420, 420, 480, 460);
        check("벽 그리기: 우클릭 드래그로 이동해도 그리던 벽은 유지", ((List<?>) fieldObj(ed, "chain")).size() == 1);
        on(() -> ed.setTool(PlanEditor.Tool.SELECT));

        // 가구 배치 도구 중 우클릭 = 선택 도구로
        on(() -> ed.setTool(PlanEditor.Tool.FURNITURE));
        click(ed, MouseEvent.BUTTON3, MouseEvent.BUTTON3_DOWN_MASK, 400, 400);
        check("가구 배치: 우클릭하면 선택 도구로 돌아감", ed.getTool() == PlanEditor.Tool.SELECT);
    }

    // ------------------------------------------------------------------
    // 크기를 바꿀 때 배경 평면도 이미지도 같이 움직이는지
    // ------------------------------------------------------------------

    private static void traceChecks(PlanEditor ed) throws Exception {
        Plan p = new Plan();
        Point2D a = new Point2D(0, 0), b = new Point2D(10000, 0), c = new Point2D(10000, 8000), d = new Point2D(0, 8000);
        p.addWall(new Wall(a, b, 150, 2400));
        p.addWall(new Wall(b, c, 150, 2400));
        p.addWall(new Wall(c, d, 150, 2400));
        p.addWall(new Wall(d, a, 150, 2400));
        p.addRoom(new Room("방", 0xBDD7EE, List.of(a, b, c, d)));
        on(() -> {
            ed.setPlan(p);
            ed.setBackgroundTrace(new BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB), 10000, 8000);
            ed.scaleAll(1.2);
        });
        check("배경 이미지: 도면과 함께 1.2배 (폭 12000, 높이 9600)", near(field(ed, "bgTraceWidthMm"), 12000) && near(field(ed, "bgTraceHeightMm"), 9600));
        check("배경 이미지: 도면 가운데 기준으로 위치도 이동 (-1000, -800)", near(field(ed, "bgTraceX"), -1000) && near(field(ed, "bgTraceY"), -800));
        check("배경 이미지: 도면과 같은 칸에 맞아 있음 (벽 시작점과 이미지 모서리의 어긋남 0)",
                near(ed.getPlan().getWalls().get(0).start().x(), field(ed, "bgTraceX")) && near(ed.getPlan().getWalls().get(0).start().y(), field(ed, "bgTraceY")));
        on(ed::undo);
        check("배경 이미지: 실행 취소하면 크기·위치도 원래대로", near(field(ed, "bgTraceWidthMm"), 10000) && near(field(ed, "bgTraceHeightMm"), 8000)
                && near(field(ed, "bgTraceX"), 0) && near(field(ed, "bgTraceY"), 0));
        check("배경 이미지: 실행 취소하면 도면도 원래대로 (10m)", near(ed.getPlan().getWalls().get(0).length(), 10000));
        on(() -> {
            ed.setPlan(new Plan());
            ed.scaleAll(2.0);
            ed.undo();   // 빈 도면에서는 기록이 없으니 아무 일도 없어야 한다
        });
        check("빈 도면에서 크기 맞추기: 아무 일도 하지 않음", ed.getPlan().isEmpty());
        on(() -> ed.clearBackgroundTrace());
    }

    // ------------------------------------------------------------------
    // 도구 모음
    // ------------------------------------------------------------------

    private static void toolbarChecks(MainFrame frame, Path out) throws Exception {
        List<String> labels = new ArrayList<>();
        List<JToolBar> bars = new ArrayList<>();
        on(() -> collect(frame.getContentPane(), labels, bars));
        for (String want : new String[]{"파일", "설계 도구", "편집 · 화면", "평면도 · 면적", "가구 제작 · 추천", "문 통과 검사",
                "평면도 이미지 인식", "건축물대장 면적으로 크기 맞추기",
                "가구 조립/만들기", "[IKEA] 가구 추천 검색", "저장", "불러오기", "실행 취소", "전체 보기"}) {
            check("도구 모음: '" + want + "' 항목이 있음", labels.contains(want));
        }
        check("카탈로그 하단 중복 버튼 제거됨", !labels.contains("부품으로 가구 만들기") && !labels.contains("[IKEA] 실시간 가구 추천"));
        check("상단 기능별 리본 탭: 5개 (+ 문 통과 검사 창 실행 버튼)", bars.size() == 5 && frame.getRibbonTabCount() == 5);
        int width = frame.getContentPane().getWidth();
        for (int i = 0; i < bars.size(); i++) {
            int need = bars.get(i).getPreferredSize().width;
            check("리본 탭 " + (i + 1) + "번째 도구 줄이 창 너비 안에 들어감 (" + need + " ≤ " + width + ")", need <= width);
        }

        // 통합 문 통과 검사 창 하나에서 판정표 ↔ 시뮬레이션 토글 동작 확인
        Plan sample = com.roomplanner.model.SamplePlan.create();
        List<Opening> sampleDoors = sample.getOpenings().stream().filter(o -> o.type() == Opening.Type.DOOR).toList();
        com.roomplanner.ui.DoorPassageDialog[] pDlg = new com.roomplanner.ui.DoorPassageDialog[1];
        on(() -> {
            pDlg[0] = new com.roomplanner.ui.DoorPassageDialog(
                    frame, sample, sample.getFurniture(), sampleDoors,
                    sample.getFurniture().get(0), sampleDoors.get(0), false);
            pDlg[0].setModalityType(Dialog.ModalityType.MODELESS);
            pDlg[0].setVisible(true);
        });
        List<String> dlgLabels = new ArrayList<>();
        on(() -> collect(pDlg[0].getContentPane(), dlgLabels, new ArrayList<>()));
        check("통합 문 통과 검사 창: 판정표/시뮬레이션 토글 버튼이 한 창에 있음",
                dlgLabels.contains("문 통과 판정표") && dlgLabels.contains("반입 시뮬레이션 (2D + 3D)"));
        check("통합 문 통과 검사 창: 기본은 판정표 모드", !pDlg[0].isSimulationMode());
        on(pDlg[0]::showSimulationMode);
        check("통합 문 통과 검사 창: 시뮬레이션 모드로 토글됨", pDlg[0].isSimulationMode());
        on(pDlg[0]::showTableMode);
        check("통합 문 통과 검사 창: 다시 판정표 모드로 토글됨", !pDlg[0].isSimulationMode());
        on(pDlg[0]::dispose);

        for (int i = 0; i < frame.getRibbonTabCount(); i++) {
            int idx = i;
            on(() -> frame.selectRibbonTab(idx));
        }
        on(() -> frame.selectRibbonTab(1));
        captureWindow(frame, out.resolve("fit-1-mainframe.png"));
    }

    private static void collect(Container c, List<String> labels, List<JToolBar> bars) {
        for (Component k : c.getComponents()) {
            if (k instanceof JToolBar tb) bars.add(tb);
            if (k instanceof AbstractButton b && b.getText() != null) labels.add(b.getText());
            if (k instanceof Container cc) collect(cc, labels, bars);
        }
    }

    // ------------------------------------------------------------------
    // 면적 맞추기 창
    // ------------------------------------------------------------------

    private static final String TITLE_XML = page(2,
            item("mgmBldrgstPk", "1001", "platPlc", "테스트시 가나구 다라동 1-2번지", "newPlatPlc", "테스트시 가나구 샘플로 3 (다라동)",
                    "bldNm", " ", "dongNm", " ", "mainAtchGbCdNm", "주건축물", "mainPurpsCdNm", "단독주택",
                    "archArea", "96", "totArea", "126", "grndFlrCnt", "1", "ugrndFlrCnt", "1", "useAprDay", "19750312"),
            item("mgmBldrgstPk", "1002", "platPlc", "테스트시 가나구 다라동 1-2번지", "bldNm", "별채", "dongNm", "나동",
                    "mainAtchGbCdNm", "부속건축물", "mainPurpsCdNm", "창고", "archArea", "20.5", "totArea", "20.5",
                    "grndFlrCnt", "1", "ugrndFlrCnt", "0", "useAprDay", "20010315"));
    private static final String FLOOR_XML = page(4,
            item("mgmBldrgstPk", "1001", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "area", "53.5"),
            item("mgmBldrgstPk", "1001", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "area", "42.5"),
            item("mgmBldrgstPk", "1001", "flrGbCd", "10", "flrGbCdNm", "지하", "flrNo", "1", "flrNoNm", "지1층", "area", "30"),
            item("mgmBldrgstPk", "1002", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "area", "20.5"));

    private static void dialogChecks(MainFrame frame, PlanEditor ed, Path out) throws Exception {
        // 10m x 8m 방 (80㎡) + 문 + 가구
        Plan plan = new Plan();
        Point2D a = new Point2D(0, 0), b = new Point2D(10000, 0), c = new Point2D(10000, 8000), d = new Point2D(0, 8000);
        Wall w0 = new Wall(a, b, 150, 2400);
        plan.addWall(w0);
        plan.addWall(new Wall(b, c, 150, 2400));
        plan.addWall(new Wall(c, d, 150, 2400));
        plan.addWall(new Wall(d, a, 150, 2400));
        plan.addRoom(new Room("거실", 0xBDD7EE, List.of(a, b, c, d)));
        plan.addOpening(new Opening(Opening.Type.DOOR, w0, 2000, 900, 0, 2100));
        plan.addFurniture(new Furniture(Furniture.Type.BED, 5000, 4000));
        on(() -> ed.setPlan(plan));

        BuildingRegistryClient fake = new BuildingRegistryClient("FAKEKEY", url -> url.contains("getBrTitleInfo") ? TITLE_XML : FLOOR_XML);
        BuildingAreaFitDialog[] holder = new BuildingAreaFitDialog[1];
        on(() -> {
            holder[0] = new BuildingAreaFitDialog(frame, ed);
            holder[0].setClient(fake);
            holder[0].setModalityType(Dialog.ModalityType.MODELESS);   // 시험에서는 기다리지 않게
            holder[0].setVisible(true);
        });
        BuildingAreaFitDialog dlg = holder[0];
        Thread.sleep(400);

        JButton apply = find(dlg, "applyBtn", JButton.class);
        JTextField legal = find(dlg, "legalCode", JTextField.class);
        JTable table = find(dlg, "buildingTable", JTable.class);
        JTextArea preview = find(dlg, "previewText", JTextArea.class);
        JLabel current = find(dlg, "currentLabel", JLabel.class);
        JTextArea status = find(dlg, "searchStatus", JTextArea.class);
        JComboBox<?> floorCombo = find(dlg, "floorCombo", JComboBox.class);
        JSpinner manual = find(dlg, "manualSpinner", JSpinner.class);

        check("창: 현재 도면 외곽 면적 80.00㎡ (방 기준)", current.getText().contains("80.00") && current.getText().contains("방"));
        check("창: 건물을 찾기 전에는 적용 불가", !apply.isEnabled());

        // 입력 오류
        on(() -> { legal.setText("123"); find(dlg, "bun", JTextField.class).setText("1"); find(dlg, "searchBtn", JButton.class).doClick(); });
        check("창: 법정동코드가 짧으면 안내", status.getText().contains("10자리"));

        // 조회
        on(() -> {
            legal.setText("1114010300");
            find(dlg, "bun", JTextField.class).setText("31");
            find(dlg, "ji", JTextField.class).setText("");
            find(dlg, "searchBtn", JButton.class).doClick();
        });
        check("창: 조회하면 건물 2건이 목록에 나옴", waitFor(() -> table.getRowCount() == 2));
        check("창: 첫 건물(주건축물)이 자동 선택됨", waitFor(() -> table.getSelectedRow() == 0));
        check("창: 건축면적 96㎡로 길이 ×1.095 미리보기", waitFor(() -> preview.getText().contains("×1.095")));
        check("창: 적용 버튼이 켜짐", waitFor(apply::isEnabled));
        check("창: 층별 면적이 불러와짐 (지하1층, 지상1층 = 2개)", waitFor(() -> floorCombo.getItemCount() == 2));
        check("창: 같은 층의 용도 두 줄이 한 층으로 합쳐짐 (96㎡)", floorCombo.getItemCount() == 2 && String.valueOf(floorCombo.getItemAt(1)).contains("96.00"));
        check("창: 다른 건물(별채)의 층은 섞이지 않음", floorCombo.getItemCount() == 2);
        captureWindow(dlg, out.resolve("fit-2-dialog.png"));

        // 기준 바꾸기
        on(() -> {
            find(dlg, "useFloor", JRadioButton.class).doClick();
            floorCombo.setSelectedIndex(0);   // 지하 1층 30㎡
        });
        check("창: 층별 면적(지하 30㎡)으로 바꾸면 길이 ×0.612", waitFor(() -> preview.getText().contains("×0.612")));
        on(() -> find(dlg, "useManual", JRadioButton.class).doClick());
        on(() -> manual.setValue(120.0));
        check("창: 직접 입력 120㎡ → 길이 ×1.225", waitFor(() -> preview.getText().contains("×1.225")));
        on(() -> manual.setValue(3000.0));
        check("창: 직접 입력 3000㎡ → '비정상적으로 큽니다' 경고", waitFor(() -> preview.getText().contains("비정상적으로 큽니다")));

        // 건축면적으로 적용 (96㎡)
        on(() -> find(dlg, "useArch", JRadioButton.class).doClick());
        check("창: 건축면적으로 되돌리면 ×1.095", waitFor(() -> preview.getText().contains("×1.095")));
        double doorWidthBefore = ed.getPlan().getOpenings().get(0).width();
        double bedWidthBefore = ed.getPlan().getFurniture().get(0).getWidth();
        on(apply::doClick);
        Plan after = ed.getPlan();
        check("적용: 도면 외곽 면적이 96.00㎡가 됨", Math.abs(PlanFootprint.measure(after).areaM2() - 96) < 0.01);
        check("적용: 가로·세로가 같은 비율 (모양 유지)", Math.abs(after.getWalls().get(0).length() / after.getWalls().get(1).length() - 10000.0 / 8000.0) < 1e-9);
        check("적용: 문 폭과 가구 크기는 그대로", after.getOpenings().get(0).width() == doorWidthBefore && after.getFurniture().get(0).getWidth() == bedWidthBefore);
        check("적용: 창 안에 결과 안내", waitFor(() -> preview.getText().contains("적용했습니다") && current.getText().contains("96.00")));
        captureWindow(dlg, out.resolve("fit-3-dialog-applied.png"));
        capture(ed, out.resolve("fit-4-plan-applied.png"));

        // 실행 취소
        on(ed::undo);
        check("실행 취소: 외곽 면적이 80㎡로 돌아옴", Math.abs(PlanFootprint.measure(ed.getPlan()).areaM2() - 80) < 0.01);
        check("실행 취소: 벽 길이가 10m로 돌아옴", Math.abs(ed.getPlan().getWalls().get(0).length() - 10000) < 1e-6);

        // 도면이 비었을 때
        on(() -> ed.setPlan(new Plan()));
        on(() -> find(dlg, "useManual", JRadioButton.class).doClick());
        on(() -> manual.setValue(50.0));
        on(() -> find(dlg, "applyBtn", JButton.class).doClick());   // 눌러 보기만 (이미 비활성이어야 함)
        check("창: 빈 도면이면 적용 불가 안내", waitFor(() -> !apply.isEnabled() && preview.getText().contains("계산할 수 없습니다")));
        on(dlg::dispose);

        // 인증키가 없을 때
        BuildingAreaFitDialog[] noKey = new BuildingAreaFitDialog[1];
        on(() -> {
            noKey[0] = new BuildingAreaFitDialog(frame, ed);
            noKey[0].setClient(null);
            noKey[0].setModalityType(Dialog.ModalityType.MODELESS);
            noKey[0].setVisible(true);
        });
        Thread.sleep(200);
        JPasswordField keyField = find(noKey[0], "keyField", JPasswordField.class);
        check("키 없음: 인증키 입력칸이 보임", keyField.isShowing());
        on(() -> {
            find(noKey[0], "legalCode", JTextField.class).setText("1114010300");
            find(noKey[0], "bun", JTextField.class).setText("31");
            find(noKey[0], "searchBtn", JButton.class).doClick();
        });
        check("키 없음: 조회하면 키를 입력하라고 안내", find(noKey[0], "searchStatus", JTextArea.class).getText().contains("인증키"));
        captureWindow(noKey[0], out.resolve("fit-5-dialog-nokey.png"));
        on(noKey[0]::dispose);
    }

    /**
     * 실제 건축물대장에는 건축면적이 0으로 적힌 건물 기록이 섞여 있다 (서울시청 지번을 조회하면 두 건 중 한 건이 그렇다).
     * 그런 건물이 맨 앞에 와도 면적이 있는 건물을 먼저 고르고, 0짜리를 고르면 이유를 알려 주어야 한다.
     */
    private static void zeroAreaChecks(MainFrame frame, PlanEditor ed) throws Exception {
        Plan plan = new Plan();
        Point2D a = new Point2D(0, 0), b = new Point2D(10000, 0), c = new Point2D(10000, 8000), d = new Point2D(0, 8000);
        plan.addWall(new Wall(a, b, 150, 2400));
        plan.addWall(new Wall(b, c, 150, 2400));
        plan.addWall(new Wall(c, d, 150, 2400));
        plan.addWall(new Wall(d, a, 150, 2400));
        plan.addRoom(new Room("거실", 0xBDD7EE, List.of(a, b, c, d)));
        on(() -> ed.setPlan(plan));

        String title = page(2,
                item("mgmBldrgstPk", "2001", "platPlc", "테스트시 가나구 다라동 9번지", "bldNm", "구관", "dongNm", " ",
                        "mainAtchGbCdNm", "주건축물", "mainPurpsCdNm", "업무시설", "archArea", "0", "totArea", "9453.87",
                        "grndFlrCnt", "7", "ugrndFlrCnt", "0", "useAprDay", "1950"),
                item("mgmBldrgstPk", "2002", "platPlc", "테스트시 가나구 다라동 9번지", "bldNm", "신관", "dongNm", " ",
                        "mainAtchGbCdNm", "주건축물", "mainPurpsCdNm", "업무시설", "archArea", "6165.24", "totArea", "83625.55",
                        "grndFlrCnt", "13", "ugrndFlrCnt", "5", "useAprDay", "20120830"));
        BuildingRegistryClient fake = new BuildingRegistryClient("FAKEKEY", url -> url.contains("getBrTitleInfo") ? title : page(0));
        BuildingAreaFitDialog[] holder = new BuildingAreaFitDialog[1];
        on(() -> {
            holder[0] = new BuildingAreaFitDialog(frame, ed);
            holder[0].setClient(fake);
            holder[0].setModalityType(Dialog.ModalityType.MODELESS);
            holder[0].setVisible(true);
        });
        BuildingAreaFitDialog dlg = holder[0];
        Thread.sleep(300);
        JTable table = find(dlg, "buildingTable", JTable.class);
        JTextArea preview = find(dlg, "previewText", JTextArea.class);
        JButton apply = find(dlg, "applyBtn", JButton.class);
        on(() -> {
            find(dlg, "legalCode", JTextField.class).setText("1114010300");
            find(dlg, "bun", JTextField.class).setText("31");
            find(dlg, "ji", JTextField.class).setText("");
            find(dlg, "searchBtn", JButton.class).doClick();
        });
        check("건축면적 0 건물: 조회하면 2건이 나옴", waitFor(() -> table.getRowCount() == 2));
        check("건축면적 0 건물: 건축면적이 적힌 건물(2번째)이 먼저 선택됨", waitFor(() -> table.getSelectedRow() == 1));
        check("건축면적 0 건물: 면적이 있는 건물은 적용할 수 있음", waitFor(apply::isEnabled));
        on(() -> table.setRowSelectionInterval(0, 0));
        check("건축면적 0 건물: 0짜리를 고르면 이유를 알려 주고 적용 불가",
                waitFor(() -> !apply.isEnabled() && preview.getText().contains("기록되어 있지 않습니다")));
        check("건축면적 0 건물: 승인일이 연도만 적혀 있어도 그대로 표시", "1950".equals(String.valueOf(table.getValueAt(0, 6))));
        on(() -> find(dlg, "useManual", JRadioButton.class).doClick());
        check("건축면적 0 건물: 직접 입력으로 바꾸면 다시 적용 가능", waitFor(apply::isEnabled));
        on(dlg::dispose);
        on(() -> ed.setPlan(new Plan()));
    }

    // ------------------------------------------------------------------
    // 도우미
    // ------------------------------------------------------------------

    private static String item(String... kv) {
        StringBuilder sb = new StringBuilder("<item>");
        for (int i = 0; i < kv.length; i += 2) sb.append('<').append(kv[i]).append('>').append(kv[i + 1]).append("</").append(kv[i]).append('>');
        return sb.append("</item>").toString();
    }

    private static String page(int total, String... items) {
        return "<response><header><resultCode>00</resultCode><resultMsg>NORMAL SERVICE</resultMsg></header><body><items>"
                + String.join("", items) + "</items><numOfRows>100</numOfRows><pageNo>1</pageNo><totalCount>" + total + "</totalCount></body></response>";
    }

    private static <T extends Component> T find(Container root, String name, Class<T> type) {
        for (Component k : root.getComponents()) {
            if (name.equals(k.getName()) && type.isInstance(k)) return type.cast(k);
            if (k instanceof Container cc) {
                T inner = find(cc, name, type);
                if (inner != null) return inner;
            }
        }
        if (root instanceof JDialog dlg) return find(dlg.getContentPane(), name, type);
        return null;
    }

    private static boolean waitFor(BooleanSupplier cond) throws Exception {
        for (int i = 0; i < 100; i++) {   // 최대 약 5초
            boolean[] ok = new boolean[1];
            SwingUtilities.invokeAndWait(() -> ok[0] = cond.getAsBoolean());
            if (ok[0]) return true;
            Thread.sleep(50);
        }
        return false;
    }

    private static void on(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    private static void mouse(PlanEditor ed, int id, int button, int mask, int x, int y, int clicks) throws Exception {
        on(() -> ed.dispatchEvent(new MouseEvent(ed, id, System.currentTimeMillis(), mask, x, y, clicks, false, button)));
    }

    /** 버튼을 눌러 (x1,y1)까지 5번에 나눠 끌고 뗀다 (화면 픽셀 좌표). */
    private static void drag(PlanEditor ed, int button, int mask, int x0, int y0, int x1, int y1) throws Exception {
        mouse(ed, MouseEvent.MOUSE_PRESSED, button, mask, x0, y0, 1);
        for (int i = 1; i <= 5; i++) {
            mouse(ed, MouseEvent.MOUSE_DRAGGED, MouseEvent.NOBUTTON, mask, x0 + (x1 - x0) * i / 5, y0 + (y1 - y0) * i / 5, 0);
        }
        mouse(ed, MouseEvent.MOUSE_RELEASED, button, 0, x1, y1, 1);
    }

    private static void click(PlanEditor ed, int button, int mask, int x, int y) throws Exception {
        mouse(ed, MouseEvent.MOUSE_PRESSED, button, mask, x, y, 1);
        mouse(ed, MouseEvent.MOUSE_RELEASED, button, 0, x, y, 1);
    }

    private static double field(Object o, String name) throws Exception {
        return ((Number) fieldObj(o, name)).doubleValue();
    }

    private static Object fieldObj(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    /**
     * 화면에 떠 있는 창을 실제 화면에서 그대로 찍는다.
     * (paint()로 그리면 화면 배율이 125% 같을 때 글자 폭이 달라 '㎡' 끝이 잘려 보이기 때문.)
     * 화면을 찍을 수 없는 환경이면 paint() 방식으로 대신한다.
     */
    private static void captureWindow(Window w, Path file) throws Exception {
        try {
            Rectangle[] r = new Rectangle[1];
            on(() -> { w.toFront(); r[0] = w.getBounds(); });
            Thread.sleep(300);
            java.awt.image.MultiResolutionImage shots = new Robot().createMultiResolutionScreenCapture(r[0]);
            List<Image> variants = shots.getResolutionVariants();
            Image best = variants.get(variants.size() - 1);   // 가장 선명한(장치 픽셀) 쪽
            if (best instanceof BufferedImage bi) {
                ImageIO.write(bi, "png", file.toFile());
                return;
            }
        } catch (AWTException | HeadlessException | SecurityException ignored) {
            // 아래에서 paint() 방식으로 대신한다
        }
        if (w instanceof RootPaneContainer rpc) capture(rpc.getContentPane(), file);
    }

    private static void capture(Component c, Path file) throws Exception {
        BufferedImage[] img = new BufferedImage[1];
        on(() -> {
            img[0] = new BufferedImage(Math.max(1, c.getWidth()), Math.max(1, c.getHeight()), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img[0].createGraphics();
            c.paint(g);
            g.dispose();
        });
        ImageIO.write(img[0], "png", file.toFile());
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "[OK]   " : "[FAIL] ") + name);
        if (!ok) failures++;
    }
}
