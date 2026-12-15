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


        // ===== 도면 크기 맞추기: Plan.scaleLayout =====
        Plan fit = new Plan();
        Point2D g0 = new Point2D(0, 0), g1 = new Point2D(6000, 0), g2 = new Point2D(6000, 4000), g3 = new Point2D(0, 4000);
        Wall fw0 = new Wall(g0, g1, 150, 2400), fw1 = new Wall(g1, g2, 150, 2400);
        Wall fw2 = new Wall(g2, g3, 150, 2400), fw3 = new Wall(g3, g0, 150, 2400);
        for (Wall x : new Wall[]{fw0, fw1, fw2, fw3}) fit.addWall(x);
        fit.addRoom(new Room("거실", 0xBDD7EE, List.of(g0, g1, g2, g3)));
        fit.addOpening(new Opening(Opening.Type.DOOR, fw0, 1000, 900, 0, 2100));        // 벽 위 중심 1450mm
        fit.addOpening(new Opening(Opening.Type.WINDOW, fw2, 2000, 1200, 900, 1200));   // 벽 위 중심 2600mm
        Furniture fitBed = new Furniture(Furniture.Type.BED, 3000, 2000);
        Furniture fitDesk = new Furniture(Furniture.Type.BED, 1000, 1000);
        double bedW = fitBed.getWidth(), bedD = fitBed.getDepth();
        fit.addFurniture(fitBed);
        fit.addFurniture(fitDesk);
        Point2D fitPivot = com.roomplanner.service.PlanFootprint.centerOf(fit);
        check("크기 맞추기: 기준점은 도면 가운데", near(fitPivot.x(), 3000) && near(fitPivot.y(), 2000));

        fit.scaleLayout(fitPivot, 1.5);
        check("크기 맞추기: 벽 길이 1.5배", near(fit.getWalls().get(0).length(), 9000) && near(fit.getWalls().get(1).length(), 6000));
        check("크기 맞추기: 벽 두께·높이는 그대로", near(fit.getWalls().get(0).thickness(), 150) && near(fit.getWalls().get(0).height(), 2400));
        check("크기 맞추기: 기준점 기준으로 늘어남", near(fit.getWalls().get(0).start().x(), -1500) && near(fit.getWalls().get(0).start().y(), -1000));
        check("크기 맞추기: 방 면적은 2.25배", near(fit.getRooms().get(0).area(), 24_000_000 * 2.25));
        Opening fitDoor = fit.getOpenings().get(0), fitWin = fit.getOpenings().get(1);
        check("크기 맞추기: 문 폭은 그대로(900)", near(fitDoor.width(), 900) && near(fitDoor.height(), 2100));
        check("크기 맞추기: 문의 벽 위 중심 위치도 1.5배", near(fitDoor.offset() + fitDoor.width() / 2, 1450 * 1.5));
        check("크기 맞추기: 창문도 같은 비율로 이동", near(fitWin.offset() + fitWin.width() / 2, 2600 * 1.5) && near(fitWin.width(), 1200));
        check("크기 맞추기: 문이 새 벽 객체에 붙어 있음", fitDoor.wall() == fit.getWalls().get(0) && fitWin.wall() == fit.getWalls().get(2));
        check("크기 맞추기: 가구 위치는 1.5배, 크기는 그대로",
                near(fitDesk.getX(), 0) && near(fitDesk.getY(), 500) && near(fitBed.getX(), 3000) && near(fitBed.getY(), 2000)
                        && near(fitDesk.getWidth(), bedW) && near(fitDesk.getDepth(), bedD));
        Plan fitBack = PlanIO.fromText(PlanIO.toText(fit));
        check("크기 맞추기: 저장했다 읽어도 같음", fitBack.getWalls().size() == 4 && fitBack.getOpenings().size() == 2
                && Math.abs(fitBack.getRooms().get(0).area() - 54_000_000) < 1);
        for (double badK : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            boolean threw = false;
            try { fit.scaleLayout(fitPivot, badK); } catch (IllegalArgumentException e) { threw = true; }
            check("크기 맞추기: 잘못된 배율 " + badK + " 거부", threw);
        }
        Plan shrink = new Plan();
        Wall sw = new Wall(new Point2D(0, 0), new Point2D(1000, 0), 150, 2400);
        shrink.addWall(sw);
        shrink.addOpening(new Opening(Opening.Type.DOOR, sw, 50, 900, 0, 2100));
        shrink.scaleLayout(new Point2D(0, 0), 0.5);
        check("크기 줄이기: 문이 벽 밖으로 나가지 않음 (offset≥0)", shrink.getOpenings().get(0).offset() >= 0);

        // ===== 도면 외곽 면적 (PlanFootprint) =====
        var fpRoomsOnly = com.roomplanner.service.PlanFootprint.measure(rectPlan(0, 0, 10000, 8000, true, true));
        check("외곽 면적: 방 있는 사각형 = 80㎡ (방 기준)",
                fpRoomsOnly.source() == com.roomplanner.service.PlanFootprint.Source.ROOMS && Math.abs(fpRoomsOnly.areaM2() - 80) < 1e-6);
        Plan twoRooms = new Plan();
        twoRooms.addRoom(new Room("a", 0, List.of(new Point2D(0, 0), new Point2D(5000, 0), new Point2D(5000, 8000), new Point2D(0, 8000))));
        twoRooms.addRoom(new Room("b", 0, List.of(new Point2D(5000, 0), new Point2D(10000, 0), new Point2D(10000, 8000), new Point2D(5000, 8000))));
        check("외곽 면적: 붙은 두 방의 합 = 80㎡", Math.abs(com.roomplanner.service.PlanFootprint.measure(twoRooms).areaM2() - 80) < 1e-6);
        Plan overlapRooms = new Plan();
        overlapRooms.addRoom(new Room("a", 0, List.of(new Point2D(0, 0), new Point2D(6000, 0), new Point2D(6000, 8000), new Point2D(0, 8000))));
        overlapRooms.addRoom(new Room("b", 0, List.of(new Point2D(4000, 0), new Point2D(10000, 0), new Point2D(10000, 8000), new Point2D(4000, 8000))));
        check("외곽 면적: 겹친 방은 한 번만 센다 = 80㎡ (합 96㎡ 아님)", Math.abs(com.roomplanner.service.PlanFootprint.measure(overlapRooms).areaM2() - 80) < 1e-6);
        Plan courtyard = new Plan();
        courtyard.addRoom(new Room("top", 0, List.of(new Point2D(0, 0), new Point2D(30000, 0), new Point2D(30000, 10000), new Point2D(0, 10000))));
        courtyard.addRoom(new Room("bottom", 0, List.of(new Point2D(0, 20000), new Point2D(30000, 20000), new Point2D(30000, 30000), new Point2D(0, 30000))));
        courtyard.addRoom(new Room("left", 0, List.of(new Point2D(0, 10000), new Point2D(10000, 10000), new Point2D(10000, 20000), new Point2D(0, 20000))));
        courtyard.addRoom(new Room("right", 0, List.of(new Point2D(20000, 10000), new Point2D(30000, 10000), new Point2D(30000, 20000), new Point2D(20000, 20000))));
        check("외곽 면적: 가운데 중정은 뺀다 = 800㎡", Math.abs(com.roomplanner.service.PlanFootprint.measure(courtyard).areaM2() - 800) < 1e-6);

        var fpWallsOnly = com.roomplanner.service.PlanFootprint.measure(rectPlan(0, 0, 10000, 8000, true, false));
        check("외곽 면적: 벽만 있는 사각형도 약 80㎡ (벽 기준, ±1.5%)",
                fpWallsOnly.source() == com.roomplanner.service.PlanFootprint.Source.WALLS && Math.abs(fpWallsOnly.areaM2() - 80) < 80 * 0.015);
        Plan lWalls = new Plan();
        Point2D[] lp = {new Point2D(0, 0), new Point2D(8000, 0), new Point2D(8000, 4000), new Point2D(4000, 4000), new Point2D(4000, 8000), new Point2D(0, 8000)};
        for (int i = 0; i < lp.length; i++) lWalls.addWall(new Wall(lp[i], lp[(i + 1) % lp.length], 150, 2400));
        check("외곽 면적: 벽만 있는 L자 도면 약 48㎡ (±2%)", Math.abs(com.roomplanner.service.PlanFootprint.measure(lWalls).areaM2() - 48) < 48 * 0.02);
        Plan withStray = rectPlan(0, 0, 10000, 8000, true, false);
        withStray.addWall(new Wall(new Point2D(13000, 0), new Point2D(16000, 0), 150, 2400));
        withStray.addWall(new Wall(new Point2D(10000, 4000), new Point2D(13000, 4000), 150, 2400));
        check("외곽 면적: 건물 밖으로 삐져나온 벽은 면적에 넣지 않는다 (±1.5%)",
                Math.abs(com.roomplanner.service.PlanFootprint.measure(withStray).areaM2() - 80) < 80 * 0.015);
        Plan openU = new Plan();
        openU.addWall(new Wall(new Point2D(0, 0), new Point2D(10000, 0), 150, 2400));
        openU.addWall(new Wall(new Point2D(10000, 0), new Point2D(10000, 8000), 150, 2400));
        openU.addWall(new Wall(new Point2D(10000, 8000), new Point2D(0, 8000), 150, 2400));
        check("외곽 면적: 벽이 닫히지 않으면 계산하지 않는다", !com.roomplanner.service.PlanFootprint.measure(openU).isValid());
        Plan halfRooms = rectPlan(0, 0, 10000, 8000, true, false);
        halfRooms.addRoom(new Room("왼쪽 방", 0, List.of(new Point2D(0, 0), new Point2D(5000, 0), new Point2D(5000, 8000), new Point2D(0, 8000))));
        var fpHalf = com.roomplanner.service.PlanFootprint.measure(halfRooms);
        check("외곽 면적: 방이 일부만 있어도 벽이 둘러싼 건물 전체를 본다 (80㎡, 벽 기준)",
                fpHalf.source() == com.roomplanner.service.PlanFootprint.Source.WALLS && Math.abs(fpHalf.areaM2() - 80) < 80 * 0.015);
        check("외곽 면적: 빈 도면은 계산 불가", !com.roomplanner.service.PlanFootprint.measure(new Plan()).isValid());

        // 맞춘 뒤에는 정말로 그 면적이 된다
        Plan toFit = rectPlan(0, 0, 6000, 4000, true, true);
        var pv = com.roomplanner.service.AreaFit.preview(com.roomplanner.service.PlanFootprint.measure(toFit).areaMm2(), 30.0);
        toFit.scaleLayout(com.roomplanner.service.PlanFootprint.centerOf(toFit), pv.lengthFactor());
        check("면적 맞추기: 24㎡ 도면을 30㎡에 맞추면 외곽 면적 30㎡",
                Math.abs(com.roomplanner.service.PlanFootprint.measure(toFit).areaM2() - 30) < 1e-6);
        check("면적 맞추기: 벽만 있는 도면도 목표 면적에 근접 (±1.5%)", Math.abs(com.roomplanner.service.PlanFootprint.measure(applied(rectPlan(0, 0, 6000, 4000, true, false), 30.0)).areaM2() - 30) < 30 * 0.015);

        // ===== 배율 판정 (AreaFit) =====
        var okPv = com.roomplanner.service.AreaFit.preview(100_000_000, 144);
        check("배율: 100㎡ → 144㎡ 는 길이 ×1.2 (정상)", Math.abs(okPv.lengthFactor() - 1.2) < 1e-9 && okPv.level() == com.roomplanner.service.AreaFit.Level.OK);
        check("배율: 100㎡ → 400㎡ (×2) 는 경고", com.roomplanner.service.AreaFit.preview(100_000_000, 400).level() == com.roomplanner.service.AreaFit.Level.WARN);
        check("배율: 100㎡ → 10000㎡ (×10) 는 확인 필수", com.roomplanner.service.AreaFit.preview(100_000_000, 10_000).level() == com.roomplanner.service.AreaFit.Level.BAD);
        check("배율: 현재 면적 0이면 적용 불가", !com.roomplanner.service.AreaFit.preview(0, 100).canApply());
        check("배율: 목표 면적 0·음수·무한대면 적용 불가",
                !com.roomplanner.service.AreaFit.preview(100_000_000, 0).canApply() && !com.roomplanner.service.AreaFit.preview(100_000_000, -5).canApply()
                        && !com.roomplanner.service.AreaFit.preview(100_000_000, Double.POSITIVE_INFINITY).canApply());

        // ===== 건축HUB 클라이언트 (통신은 미리 만든 응답으로 대신) =====
        var lot = com.roomplanner.service.BuildingRegistryClient.Lot.of("1114010300", "31", "2", false);
        check("지번: 법정동코드 10자리를 시군구·법정동으로 나눔", lot.sigunguCd().equals("11140") && lot.bjdongCd().equals("10300"));
        check("지번: 본번·부번을 4자리로 채움", lot.bun().equals("0031") && lot.ji().equals("0002") && lot.platGbCd().equals("0"));
        check("지번: 부번을 비우면 0000, 산 번지는 platGbCd=1",
                com.roomplanner.service.BuildingRegistryClient.Lot.of("11140-10300", "7", "", true).ji().equals("0000")
                        && com.roomplanner.service.BuildingRegistryClient.Lot.of("1114010300", "7", "", true).platGbCd().equals("1"));
        check("지번: 법정동코드가 10자리가 아니면 거부", throwsIae(() -> com.roomplanner.service.BuildingRegistryClient.Lot.of("111401030", "1", "", false)));
        check("지번: 본번이 비어 있으면 거부", throwsIae(() -> com.roomplanner.service.BuildingRegistryClient.Lot.of("1114010300", " ", "", false)));
        check("지번: 본번이 숫자 5자리면 거부", throwsIae(() -> com.roomplanner.service.BuildingRegistryClient.Lot.of("1114010300", "12345", "", false)));
        check("인증키: %가 들어간 Encoding 키는 한 번 풀어 둔다", com.roomplanner.service.BuildingRegistryClient.normalizeKey(" ab%2Bcd%3D ").equals("ab+cd="));
        check("인증키: 평범한 키는 그대로", com.roomplanner.service.BuildingRegistryClient.normalizeKey("  abc123  ").equals("abc123"));

        final String testKey = "TESTKEY0123456789abcdef";
        String[] seenUrl = new String[1];
        String titleXml = xmlPage(2,
                xmlItem("mgmBldrgstPk", "1001", "platPlc", "테스트시 가나구 다라동 1-2번지", "newPlatPlc", "테스트시 가나구 샘플로 3 (다라동)",
                        "bldNm", " ", "dongNm", " ", "mainAtchGbCdNm", "주건축물", "mainPurpsCdNm", "단독주택",
                        "archArea", "96", "totArea", "96", "grndFlrCnt", "1", "ugrndFlrCnt", "0", "useAprDay", "1975    "),
                xmlItem("mgmBldrgstPk", "1002", "platPlc", "테스트시 가나구 다라동 1-2번지", "bldNm", "별채", "dongNm", "나동",
                        "mainAtchGbCdNm", "부속건축물", "mainPurpsCdNm", "창고", "archArea", "20.5", "totArea", "20.5", "grndFlrCnt", "1", "ugrndFlrCnt", "0", "useAprDay", "20010315"));
        var okClient = new com.roomplanner.service.BuildingRegistryClient(testKey, url -> { seenUrl[0] = url; return titleXml; });
        try {
            var found = okClient.findBuildings(lot);
            check("건축HUB: 표제부 2건 해석", found.size() == 2);
            check("건축HUB: 건축면적(㎡) 읽음", Math.abs(found.get(0).archAreaM2() - 96) < 1e-9 && Math.abs(found.get(1).archAreaM2() - 20.5) < 1e-9);
            check("건축HUB: 공백 한 칸짜리 값은 비어 있는 것으로 정리", found.get(0).buildingName().isEmpty() && found.get(0).dongName().isEmpty());
            check("건축HUB: 건물명이 없으면 도로명주소로 표시", found.get(0).displayName().startsWith("테스트시 가나구 샘플로 3"));
            check("건축HUB: 주건축물/부속건축물·용도·층수·승인일", found.get(0).kind().equals("주건축물") && found.get(1).kind().equals("부속건축물")
                    && found.get(1).mainPurpose().equals("창고") && found.get(0).groundFloors() == 1 && found.get(0).approvalDate().equals("1975"));
            check("건축HUB: 요청 주소에 지번과 키가 들어감", seenUrl[0].contains("getBrTitleInfo") && seenUrl[0].contains("sigunguCd=11140")
                    && seenUrl[0].contains("bjdongCd=10300") && seenUrl[0].contains("bun=0031") && seenUrl[0].contains("ji=0002")
                    && seenUrl[0].contains("serviceKey=" + testKey));
        } catch (Exception e) {
            check("건축HUB: 표제부 조회 (예외 " + e + ")", false);
        }

        String floorXml = xmlPage(4,
                xmlItem("mgmBldrgstPk", "1001", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "mainPurpsCdNm", "제조업소", "area", "53.5"),
                xmlItem("mgmBldrgstPk", "1001", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "mainPurpsCdNm", "단독주택", "area", "42.5"),
                xmlItem("mgmBldrgstPk", "1001", "flrGbCd", "10", "flrGbCdNm", "지하", "flrNo", "1", "flrNoNm", "지1층", "mainPurpsCdNm", "창고", "area", "30"),
                xmlItem("mgmBldrgstPk", "1002", "flrGbCd", "20", "flrGbCdNm", "지상", "flrNo", "1", "flrNoNm", "1층", "mainPurpsCdNm", "창고", "area", "20.5"));
        var floorClient = new com.roomplanner.service.BuildingRegistryClient(testKey, url -> floorXml);
        try {
            var floorsOf1001 = floorClient.findFloorAreas(lot, "1001");
            check("층별 면적: 선택한 건물(1001)의 층만 남김", floorsOf1001.size() == 2);
            check("층별 면적: 같은 층의 용도별 행을 합산 (53.5 + 42.5 = 96)",
                    Math.abs(floorsOf1001.get(1).areaM2() - 96) < 1e-9 && floorsOf1001.get(1).useCount() == 2);
            check("층별 면적: 지하가 먼저, 그다음 지상", floorsOf1001.get(0).zone().equals("지하") && floorsOf1001.get(1).zone().equals("지상"));
            check("층별 면적: 층 이름", floorsOf1001.get(0).label().equals("지1층") && floorsOf1001.get(1).label().equals("1층"));
            check("층별 면적: 건물을 지정하지 않으면 모든 건물", floorClient.findFloorAreas(lot, "").size() == 3);
        } catch (Exception e) {
            check("층별 면적 (예외 " + e + ")", false);
        }

        String authErr = "<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE_KEY_IS_NOT_REGISTERED_ERROR</errMsg>"
                + "<returnAuthMsg>등록되지 않은 서비스키</returnAuthMsg><returnReasonCode>30</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>";
        check("건축HUB 오류: 등록되지 않은 키 → 알기 쉬운 안내, 키는 노출 안 함",
                apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> authErr), lot, "등록되어 있지 않습니다", testKey));
        String denied = "<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ACCESS DENIED ERROR</errMsg><returnReasonCode>20</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>";
        check("건축HUB 오류: 승인되지 않은 서비스 → 안내", apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> denied), lot, "승인되지 않았습니다", testKey));
        check("건축HUB 오류: 서버가 HTML을 주면 해석 실패 안내", apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> "<html><body>502</body></html>"), lot, "해석하지 못했습니다", testKey));
        check("건축HUB 오류: 연결 실패 메시지에 키가 섞여도 가려서 보여 줌",
                apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> { throw new java.io.IOException("connect failed " + url); }), lot, "연결하지 못했습니다", testKey));
        check("건축HUB 오류: 키가 없으면 조회 전에 안내", apiError(new com.roomplanner.service.BuildingRegistryClient("", url -> titleXml), lot, "인증키가 없습니다", testKey));
        String badCode = "<response><header><resultCode>10</resultCode><resultMsg>INVALID REQUEST PARAMETER</resultMsg></header></response>";
        check("건축HUB 오류: 결과 코드가 00이 아니면 오류로 처리", apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> badCode), lot, "서비스 오류(10)", testKey));
        check("건축HUB: 결과가 없으면(totalCount 0) 빈 목록",
                noResult(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> xmlPage(0)), lot));

        int[] calls = {0};
        var pagedClient = new com.roomplanner.service.BuildingRegistryClient(testKey, url -> {
            calls[0]++;
            boolean second = url.contains("pageNo=2");
            String[] items = new String[second ? 20 : 100];
            for (int i = 0; i < items.length; i++) items[i] = xmlItem("mgmBldrgstPk", String.valueOf(second ? 100 + i : i), "archArea", "10");
            return xmlPage(120, items);
        });
        try {
            check("건축HUB: 100건이 넘으면 다음 쪽까지 가져옴 (120건, 요청 2번)", pagedClient.findBuildings(lot).size() == 120 && calls[0] == 2);
        } catch (Exception e) {
            check("건축HUB: 쪽 넘김 (예외 " + e + ")", false);
        }

        // 외부 엔티티(XXE) 공격이 담긴 응답은 무시되어야 한다
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///C:/Windows/win.ini\">]><response><header><resultCode>00</resultCode></header><body><items><item><bldNm>&x;</bldNm></item></items></body></response>";
        check("건축HUB: DOCTYPE(외부 엔티티)이 든 응답은 거부", apiError(new com.roomplanner.service.BuildingRegistryClient(testKey, url -> xxe), lot, "해석하지 못했습니다", testKey));

        // 문 통과 검사: 여유 폭 기준 3단계 판정 (통과 가능 / 여유 좁음 / 통과 불가)
        var checker = new com.roomplanner.service.DoorPassageChecker();
        Opening testDoor = new Opening(Opening.Type.DOOR, new Wall(new Point2D(0, 0), new Point2D(3000, 0), 150, 2400), 500, 900, 0, 2100);
        Furniture wideOk = new Furniture(Furniture.Type.DESK, 0, 0);
        wideOk.setWidth(1200); wideOk.setDepth(600); wideOk.setHeight(750);   // 900 - 600 = 300mm >= 50mm
        Furniture narrowWarn = new Furniture(Furniture.Type.SOFA, 0, 0);
        narrowWarn.setWidth(1800); narrowWarn.setDepth(870); narrowWarn.setHeight(800);   // 900 - 870 = 30mm < 50mm (눕혀도 800 -> 100mm? 아님 눕히기 전 기본 자세가 먼저 통과!)
        // 눕혀도 좁은 경우 검증 (높이도 880으로 설정)
        narrowWarn.setHeight(880);   // 900 - 870 = 30mm < 50mm
        Furniture tooBig = new Furniture(Furniture.Type.BED, 0, 0);
        tooBig.setWidth(2000); tooBig.setDepth(1800); tooBig.setHeight(1500);
        check("문 통과 판정: 여유 30cm → PASS", checker.check(wideOk, testDoor).status() == com.roomplanner.service.DoorPassageChecker.Status.PASS);
        check("문 통과 판정: 여유 3cm(<5cm) → WARN", checker.check(narrowWarn, testDoor).status() == com.roomplanner.service.DoorPassageChecker.Status.WARN);
        check("문 통과 판정: 단면 초과 → FAIL", checker.check(tooBig, testDoor).status() == com.roomplanner.service.DoorPassageChecker.Status.FAIL);

        System.out.println(failures == 0 ? "\n모든 검사 통과" : "\n실패 " + failures + "건");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }

    /** x,y,w,h 사각형의 벽 4개(withWalls)와 방(withRoom)을 가진 도면. */
    private static Plan rectPlan(double x, double y, double w, double h, boolean withWalls, boolean withRoom) {
        Point2D a = new Point2D(x, y), b = new Point2D(x + w, y), c = new Point2D(x + w, y + h), d = new Point2D(x, y + h);
        Plan p = new Plan();
        if (withWalls) {
            p.addWall(new Wall(a, b, 150, 2400));
            p.addWall(new Wall(b, c, 150, 2400));
            p.addWall(new Wall(c, d, 150, 2400));
            p.addWall(new Wall(d, a, 150, 2400));
        }
        if (withRoom) p.addRoom(new Room("방", 0xBDD7EE, List.of(a, b, c, d)));
        return p;
    }

    /** 도면의 외곽 면적을 target㎡에 맞춘 뒤의 도면. */
    private static Plan applied(Plan p, double targetM2) {
        var pv = com.roomplanner.service.AreaFit.preview(com.roomplanner.service.PlanFootprint.measure(p).areaMm2(), targetM2);
        p.scaleLayout(com.roomplanner.service.PlanFootprint.centerOf(p), pv.lengthFactor());
        return p;
    }

    private static String xmlItem(String... kv) {
        StringBuilder sb = new StringBuilder("<item>");
        for (int i = 0; i < kv.length; i += 2) sb.append('<').append(kv[i]).append('>').append(kv[i + 1]).append("</").append(kv[i]).append('>');
        return sb.append("</item>").toString();
    }

    private static String xmlPage(int total, String... items) {
        return "<response><header><resultCode>00</resultCode><resultMsg>NORMAL SERVICE</resultMsg></header><body><items>"
                + String.join("", items) + "</items><numOfRows>100</numOfRows><pageNo>1</pageNo><totalCount>" + total + "</totalCount></body></response>";
    }

    private static boolean throwsIae(Runnable r) {
        try { r.run(); return false; } catch (IllegalArgumentException e) { return true; }
    }

    /** 조회하면 ApiException이 나고, 그 메시지에 expect가 들어 있으며 키는 들어 있지 않은지. */
    private static boolean apiError(com.roomplanner.service.BuildingRegistryClient c,
                                    com.roomplanner.service.BuildingRegistryClient.Lot lot, String expect, String key) {
        try {
            c.findBuildings(lot);
            return false;
        } catch (com.roomplanner.service.BuildingRegistryClient.ApiException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            return m.contains(expect) && !m.contains(key);
        }
    }

    private static boolean noResult(com.roomplanner.service.BuildingRegistryClient c, com.roomplanner.service.BuildingRegistryClient.Lot lot) {
        try { return c.findBuildings(lot).isEmpty(); } catch (Exception e) { return false; }
    }


    private static void check(String name, boolean ok) {
        System.out.println((ok ? "[OK]   " : "[FAIL] ") + name);
        if (!ok) failures++;
    }
}
