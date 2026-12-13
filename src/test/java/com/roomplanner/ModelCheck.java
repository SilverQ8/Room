package com.roomplanner;

import com.roomplanner.model.*;

import java.util.List;

/** 화면 없이 모델 로직만 검사한다. 실패하면 종료 코드 1. */
public class ModelCheck {
    private static int failures = 0;

    public static void main(String[] args) {
        // 1단계: 거리/중점/벽 길이·각도
        Point2D a = new Point2D(0, 0), b = new Point2D(4000, 0), c = new Point2D(4000, 3000), d = new Point2D(0, 3000);
        check("거리", near(a.distanceTo(c), 5000));
        check("중점", a.midpoint(c).equals(new Point2D(2000, 1500)));
        Wall w = new Wall(b, c, 150, 2400);
        check("벽 길이", near(w.length(), 3000));
        check("벽 각도 90도", near(Math.toDegrees(w.angle()), 90));
        check("벽까지 거리", near(w.distanceTo(new Point2D(4500, 1500)), 500));

        // 방 면적/내부 판정/무게중심
        Room room = new Room("r", 0xFF0000, List.of(a, b, c, d));
        check("면적 12m²", near(room.area(), 12_000_000));
        check("방 안", room.contains(new Point2D(2000, 1500)));
        check("방 밖", !room.contains(new Point2D(5000, 1500)));
        check("무게중심", near(room.centroid().x(), 2000) && near(room.centroid().y(), 1500));
        Room reversed = new Room("r", 0, List.of(d, c, b, a));
        check("시계/반시계 모두 양수 면적", near(reversed.area(), 12_000_000));

        // 삼각분할: 오목한 L자 (면적 = 삼각형 면적의 합이어야 한다)
        List<Point2D> lShape = List.of(new Point2D(0, 0), new Point2D(4000, 0), new Point2D(4000, 2000),
                new Point2D(2000, 2000), new Point2D(2000, 4000), new Point2D(0, 4000));
        List<int[]> tris = Triangulator.triangulate(lShape);
        double sum = 0;
        for (int[] t : tris) {
            Point2D p = lShape.get(t[0]), q = lShape.get(t[1]), r = lShape.get(t[2]);
            sum += Math.abs((q.x() - p.x()) * (r.y() - p.y()) - (r.x() - p.x()) * (q.y() - p.y())) / 2;
        }
        check("L자 삼각형 4개", tris.size() == 4);
        check("L자 면적 합 12m²", near(sum, 12_000_000));

        // 개구부 배치
        Opening door = Opening.place(Opening.Type.DOOR, new Wall(a, b, 150, 2400), 2000);
        check("문 폭 900", door != null && near(door.width(), 900));
        check("짧은 벽엔 문 없음", Opening.place(Opening.Type.DOOR, new Wall(a, new Point2D(400, 0), 150, 2400), 200) == null);

        // 가구: 바닥 면, 회전, 내부 판정 (침대 1600 x 2000, 중심 (1000,1000))
        Furniture bed = new Furniture(Furniture.Type.BED, 1000, 1000);
        check("가구 꼭짓점 4개", bed.corners().size() == 4);
        check("앞면(0번-1번 꼭짓점)이 도면 위쪽", near(bed.corners().get(0).y(), 0) && near(bed.corners().get(1).y(), 0));
        check("가구 안", bed.contains(new Point2D(1700, 1000)));
        check("가구 밖", !bed.contains(new Point2D(1900, 1000)));
        bed.rotate90();
        check("90도 회전: 가로/세로 바뀜", bed.contains(new Point2D(1900, 1000)) && !bed.contains(new Point2D(1000, 1900)));
        bed.setRotation(450);
        check("회전각은 0~360으로 정규화", near(bed.getRotation(), 90));

        // 충돌: 벽(y=0, 두께 150 → -75~75), 가구끼리, 문 자리
        Plan cp = new Plan();
        Wall cw = new Wall(new Point2D(0, 0), new Point2D(5000, 0), 150, 2400);
        cp.addWall(cw);
        check("벽에 맞닿기만 하면 충돌 아님", !cp.collides(new Furniture(Furniture.Type.DESK, 1000, 375)));
        check("벽을 파고들면 충돌", cp.collides(new Furniture(Furniture.Type.DESK, 1000, 330)));
        Furniture chairInDoorway = new Furniture(Furniture.Type.CHAIR, 2500, 100);
        check("문이 없으면 그 자리 의자는 벽과 충돌", cp.collides(chairInDoorway));
        cp.addOpening(Opening.place(Opening.Type.DOOR, cw, 2500));
        check("문 자리의 의자는 충돌 아님", !cp.collides(chairInDoorway));
        Furniture b1 = new Furniture(Furniture.Type.BED, 2000, 2000);
        Furniture b2 = new Furniture(Furniture.Type.BED, 3000, 2000);   // 1000 떨어짐, 폭 1600 → 겹침
        Furniture b3 = new Furniture(Furniture.Type.BED, 3600, 2000);   // 1600 떨어짐 → 딱 맞닿음
        cp.addFurniture(b1);
        cp.addFurniture(b2);
        check("가구끼리 겹침: 둘 다 표시", cp.collidingFurniture().size() == 2);
        cp.removeFurniture(b2);
        cp.addFurniture(b3);
        check("가구끼리 맞닿음은 충돌 아님", cp.collidingFurniture().isEmpty());

        // 저장/불러오기 왕복
        Plan sample = SamplePlan.create();
        check("예제: 가구 6개", sample.getFurniture().size() == 6);
        check("예제: 겹치는 가구 없음", sample.collidingFurniture().isEmpty());
        String text = PlanIO.toText(sample);
        Plan back = PlanIO.fromText(text);
        check("왕복: 벽 7", back.getWalls().size() == 7);
        check("왕복: 개구부 6", back.getOpenings().size() == 6);
        check("왕복: 방 2", back.getRooms().size() == 2);
        check("왕복: 텍스트 동일", PlanIO.toText(back).equals(text));
        check("왕복: 한글 이름 유지", back.getRooms().get(0).getName().equals("거실"));
        check("왕복: 가구 6개", back.getFurniture().size() == 6);
        Furniture tv = back.getFurniture().get(0);
        check("왕복: 가구 종류/회전/위치 유지", tv.getType() == Furniture.Type.TV_STAND && near(tv.getRotation(), 90)
                && near(tv.getX(), 300) && near(tv.getY(), 2800));

        // 벽 삭제 시 그 벽의 개구부도 사라짐
        Wall mid = back.getWalls().get(6);
        int before = back.getOpenings().size();
        back.removeWall(mid);
        check("벽 삭제 → 문도 삭제", back.getOpenings().size() == before - 1 && back.getWalls().size() == 6);

        // ------------------------------------------------------------------
        // SE(2) 문 통과 모션 플래너 검증 (가짜 회전 방지, 코너 회전 탐색, 물리 접촉 정지)
        // ------------------------------------------------------------------
        com.roomplanner.service.PassageMotionPlanner planner = new com.roomplanner.service.PassageMotionPlanner();
        Plan simPlan = SamplePlan.create();
        List<Opening> simDoors = simPlan.getOpenings().stream().filter(o -> o.type() == Opening.Type.DOOR).toList();
        Opening frontDoor = simDoors.get(1); // 거실 외벽 현관문 (폭 900, 높이 2100)
        Furniture simBed = simPlan.getFurniture().get(2); // 침대 1600x2000x700
        Furniture simSofa = simPlan.getFurniture().get(1); // 소파 1800x850x800
        Furniture simDesk = simPlan.getFurniture().get(4); // 책상 1200x600x750

        // 1) 열린 공간에서 침대 AUTO: 옆으로 눕혀서(700x2000) 불필요한 회전(0도) 없이 일직선 통과해야 함
        var openBedRes = planner.planPassage(simPlan, simBed, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.AUTO,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.PLAN_ONLY, false, false);
        check("플래너(열린 문): 침대 자동 눕혀 통과 성공", openBedRes.passed()
                && openBedRes.posture().mode() == com.roomplanner.service.PassageMotionPlanner.PostureMode.TILT_SIDE);
        check("플래너(열린 문): 불필요한 회전 없음(0도 직진)", openBedRes.totalRotationSweepDeg() < 1.0);

        // 2) 침대 기본 자세(1600x2000) 강제: 900 문에 걸려 실패하고, 어떤 프레임에서도 벽을 뚫고 들어가지 않아야 함!
        var blockedBedRes = planner.planPassage(simPlan, simBed, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.UPRIGHT,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.PLAN_ONLY, false, false);
        boolean neverOverlapsWall = true;
        for (var fr : blockedBedRes.frames()) {
            for (Wall wl : simPlan.getWalls()) {
                for (List<Point2D> solid : simPlan.wallSolids(wl)) {
                    if (Geometry.overlap(fr.corners(), solid)) neverOverlapsWall = false;
                }
            }
        }
        var lastBlockedFrame = blockedBedRes.frames().get(blockedBedRes.frames().size() - 1);
        check("플래너(폭 초과): 침대 기본 자세 통과 불가 판정", !blockedBedRes.passed());
        check("플래너(폭 초과): 벽 투과(클리핑) 0건 — 문틀 앞 물리 정지", neverOverlapsWall && lastBlockedFrame.blockedHere());
        check("플래너(폭 초과): 실제 문틀 충돌 접촉점 검출", !lastBlockedFrame.contactPoints().isEmpty());

        // 3) 좁은 복도(105cm) 코너 회전 진입: 책상(1200x600)은 직진 불가하지만 SE(2) 회전 경로로 무충돌 통과해야 함!
        var cornerDeskRes = planner.planPassage(simPlan, simDesk, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.UPRIGHT,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.HALL_105, false, false);
        boolean cornerCollisionFree = true;
        for (var fr : cornerDeskRes.frames()) {
            for (Wall wl : simPlan.getWalls()) {
                for (List<Point2D> solid : simPlan.wallSolids(wl)) {
                    if (Geometry.overlap(fr.corners(), solid)) cornerCollisionFree = false;
                }
            }
            for (Wall cw2 : cornerDeskRes.extraCorridorWalls()) {
                if (Geometry.overlap(fr.corners(), Geometry.thickLine(cw2.start(), cw2.end(), cw2.thickness()))) {
                    cornerCollisionFree = false;
                }
            }
        }
        check("플래너(105cm 협소 복도): 책상 SE(2) 코너 회전 통과 성공", cornerDeskRes.passed() && cornerDeskRes.totalRotationSweepDeg() > 45.0);
        check("플래너(105cm 협소 복도): 전 프레임 벽·복도 무충돌 증명", cornerCollisionFree);

        // 4) 소파(1800x850x800) 120cm 복도: 기본 자세(1800x850)는 코너에서 끼여 실패하지만, AUTO(옆으로 세움 800x850, 높이 1800)는 통과!
        var sofaUprightHall = planner.planPassage(simPlan, simSofa, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.UPRIGHT,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.HALL_120, false, false);
        var sofaAutoHall = planner.planPassage(simPlan, simSofa, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.AUTO,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.HALL_120, false, false);
        check("플래너(120cm 복도 소파): 수평 자세 코너 끼임 vs 세워 돌리기 통과", !sofaUprightHall.passed() && sofaAutoHall.passed());

        // 5) 문 높이(2100)보다 높은 가구 자세(2300) 상단 문틀(상인방) 충돌 정지 검증
        Furniture tallSofa = new Furniture(Furniture.Type.SOFA, 2500, 2000);
        tallSofa.setWidth(2300); // 옆으로 세우면 높이 2300 > 문 높이 2100
        var tallFail = planner.planPassage(simPlan, tallSofa, frontDoor,
                com.roomplanner.service.PassageMotionPlanner.PostureMode.TILT_SIDE,
                com.roomplanner.service.PassageMotionPlanner.CorridorPreset.PLAN_ONLY, false, false);
        check("플래너(높이 초과): 상단 문틀 충돌 정지 감지", !tallFail.passed()
                && tallFail.frames().get(tallFail.frames().size() - 1).heightBlocked());

        // 전개도 커스텀 가구: 6면 실루엣 교집합 + PlanIO 왕복
        java.awt.image.BufferedImage[] faces = new java.awt.image.BufferedImage[6];
        // 앞면(FRONT) 왼쪽 절반만 색칠 → 복셀도 x 왼쪽 절반만 남아야 함
        faces[CustomShape.Face.FRONT.ordinal()] = new java.awt.image.BufferedImage(100, 100, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D fg = faces[CustomShape.Face.FRONT.ordinal()].createGraphics();
        fg.setColor(java.awt.Color.WHITE);
        fg.fillRect(0, 0, 100, 100);
        fg.setColor(new java.awt.Color(0x8B5A2B));
        fg.fillRect(0, 0, 50, 100);
        fg.dispose();

        CustomShape carved = CustomShape.fromNetFaces(faces, 1000, 600, 800, 0x8B5A2B, false);
        int totalCells = carved.getNx() * carved.getNy() * carved.getNz();
        check("전개도 실루엣: 절반만 남음", carved.filledCount() == totalCells / 2);
        check("전개도 실루엣: 왼쪽 채워짐, 오른쪽 비어있음",
                carved.isFilled(0, 0, 0) && !carved.isFilled(carved.getNx() - 1, 0, 0));

        Plan customPlan = new Plan();
        Furniture cf = new Furniture(Furniture.Type.CUSTOM, 1500, 1200);
        cf.setName("내 의자");
        cf.setWidth(1000);
        cf.setDepth(600);
        cf.setHeight(800);
        cf.setCustomShape(carved);
        customPlan.addFurniture(cf);
        Plan customBack = PlanIO.fromText(PlanIO.toText(customPlan));
        Furniture cfBack = customBack.getFurniture().get(0);
        check("전개도 커스텀 가구: PlanIO 왕복 유지",
                cfBack.getType() == Furniture.Type.CUSTOM
                        && cfBack.getCustomShape() != null
                        && cfBack.getCustomShape().filledCount() == carved.filledCount()
                        && cfBack.getCustomShape().encode().equals(carved.encode()));

        // 부품 조립 커스텀 가구
        java.util.List<BoxPart> chair = BoxPart.preset("의자");
        double[] cb = BoxPart.bounds(chair);
        check("부품: 의자 크기 500x500x850", near(cb[3], 500) && near(cb[4], 500) && near(cb[5], 850));
        CustomShape cs = CustomShape.fromParts(chair, 32);
        check("부품: 형상이 비어 있지 않음", cs != null && !cs.isEmpty());
        // 좌판 아래(다리 사이)는 비어 있고, 모서리 기둥(다리)은 바닥까지 채워져야 한다
        int cx = cs.getNx() / 2;
        check("부품: 다리 사이 바닥은 비어 있음", !cs.isFilled(cx, 0, cs.getNz() / 2));
        check("부품: 모서리 다리는 바닥부터 채워짐",
                cs.isFilled(0, 0, 0) && cs.isFilled(cs.getNx() - 1, 0, 0)
                        && cs.isFilled(0, 0, cs.getNz() - 1) && cs.isFilled(cs.getNx() - 1, 0, cs.getNz() - 1));
        check("부품: 좌판 높이에는 가운데도 채워짐", cs.isFilled(cx, cs.getNy() / 2, cs.getNz() / 2));
        check("부품: 맨 위(등받이)는 뒤쪽만 채워짐",
                cs.isFilled(cx, cs.getNy() - 1, 0) && !cs.isFilled(cx, cs.getNy() - 1, cs.getNz() - 1));

        // 칸보다 얇은 부품도 사라지지 않는다
        java.util.List<BoxPart> thin = new java.util.ArrayList<>();
        thin.add(new BoxPart("바닥판", 0, 0, 0, 2000, 2000, 5, 0xFF0000));
        thin.add(new BoxPart("기둥", 0, 0, 0, 5, 5, 2000, 0x00FF00));
        CustomShape ts = CustomShape.fromParts(thin, 32);
        check("부품: 얇은 부품도 한 칸은 남음", ts.isFilled(ts.getNx() - 1, 0, ts.getNz() - 1) && ts.isFilled(0, ts.getNy() - 1, 0));

        // 원점이 0이 아니어도 같은 모양, 뒤 부품이 색을 덮음
        java.util.List<BoxPart> moved = new java.util.ArrayList<>();
        for (BoxPart p : chair) { BoxPart q = p.copy(); q.x += 3000; q.y -= 700; q.z += 100; moved.add(q); }
        check("부품: 위치를 통째로 옮겨도 형상 동일", CustomShape.fromParts(moved, 32).encode().equals(cs.encode()));
        java.util.List<BoxPart> overlap = new java.util.ArrayList<>();
        overlap.add(new BoxPart("a", 0, 0, 0, 100, 100, 100, 0xFF0000));
        overlap.add(new BoxPart("b", 0, 0, 0, 100, 100, 100, 0x0000FF));
        check("부품: 나중 부품 색이 덮음", CustomShape.fromParts(overlap, 8).getRgb(0, 0, 0) == 0x0000FF);
        check("부품: 빈 목록은 null", CustomShape.fromParts(new java.util.ArrayList<>(), 32) == null);
        for (String name : new String[]{"의자", "책상", "책장", "소파"}) {
            CustomShape ps = CustomShape.fromParts(BoxPart.preset(name), 32);
            check("부품: 예시 '" + name + "' 생성 + 저장 왕복", ps != null && !ps.isEmpty()
                    && CustomShape.decode(ps.encode()).encode().equals(ps.encode()));
        }

        // 평면도 이미지 자동 벽 인식 검증 (합성 직교 평면도: 얇은 치수선 무시 + 굵은 벽체 추출)
        java.awt.image.BufferedImage mockFp = new java.awt.image.BufferedImage(400, 300, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D mg = mockFp.createGraphics();
        mg.setColor(java.awt.Color.WHITE);
        mg.fillRect(0, 0, 400, 300);
        // 굵은 벽체 (두께 10px)
        mg.setColor(java.awt.Color.BLACK);
        mg.setStroke(new java.awt.BasicStroke(10f));
        mg.drawRect(60, 50, 260, 180);
        // 내부 칸막이 벽
        mg.drawLine(190, 50, 190, 230);
        // 얇은 치수선 (두께 1px -> 모폴로지 열기로 제거되어야 함)
        mg.setStroke(new java.awt.BasicStroke(1f));
        mg.drawLine(60, 25, 320, 25);
        mg.dispose();

        com.roomplanner.service.FloorplanImageImporter fpImporter = new com.roomplanner.service.FloorplanImageImporter();
        var fpRes = fpImporter.detectWalls(mockFp, com.roomplanner.service.FloorplanImageImporter.Params.defaults());
        Plan fpPlan = fpImporter.toPlan(fpRes, 20.0, 150.0, 2400.0);
        check("평면도 인식: 얇은 치수선 제외하고 굵은 벽 5개 이상 추출", fpPlan.getWalls().size() >= 5 && fpPlan.getWalls().size() <= 7);

        System.out.println(failures == 0 ? "\n모든 검사 통과" : "\n실패 " + failures + "건");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "[OK]   " : "[FAIL] ") + name);
        if (!ok) failures++;
    }
}
