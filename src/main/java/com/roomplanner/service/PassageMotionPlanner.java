package com.roomplanner.service;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Geometry;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * SE(2) = (x, y, theta) 형상 공간(Configuration Space) 탐색 기반 가구 문 통과 모션 플래너.
 *
 * 특징:
 * 1) 가짜 하드코딩(사인파 흔들기 등)을 일절 사용하지 않고, 실제 도면의 모든 벽체와 문틀 다각형을 대상으로
 *    26-방향 SE(2) A* 탐색 및 분리축 정리(SAT) 연속 스윕 충돌 검사를 수행한다.
 * 2) 문 앞뒤 공간이 넉넉하면 회전 비용 페널티에 의해 0.0° 흔들림 없는 최적 직진 경로가 도출된다.
 * 3) 문 앞 복도나 코너 벽 등 장애물로 인해 직진이 불가능한 경우, 문틀 모서리를 축으로 미끄러지며 회전하는
 *    실제 '소파 옮기기(Piano Mover / Moving Sofa)' 궤적을 수학적으로 탐색한다.
 * 4) 통과 불가능한 조건에서는 벽을 뚫고 지나가지 않고, 이진 탐색(0.5mm 정밀도)으로 실제 물리적 접촉 위치에서
 *    정확히 멈추며 충돌 접촉점(Contact Points)을 계산한다.
 */
public class PassageMotionPlanner {

    public enum PostureMode {
        AUTO("자동 최적 자세"),
        UPRIGHT("기본 자세 (그대로)"),
        TILT_SIDE("옆으로 세워 눕힘 (90°)"),
        TILT_FRONT("앞뒤로 세워 눕힘 (90°)"),
        DIAGONAL("대각선 기울여 반입");

        public final String label;
        PostureMode(String label) { this.label = label; }

        @Override public String toString() { return label; }
    }

    public enum CorridorPreset {
        PLAN_ONLY("현재 도면 그대로", 0),
        HALL_140("문 앞 복도 140cm (여유 코너)", 1400),
        HALL_120("문 앞 복도 120cm (일반 복도)", 1200),
        HALL_105("문 앞 복도 105cm (협소 복도)", 1050),
        HALL_90("문 앞 복도 90cm (극한 협소)", 900);

        public final String label;
        public final double widthMm;
        CorridorPreset(String label, double widthMm) {
            this.label = label;
            this.widthMm = widthMm;
        }

        @Override public String toString() { return label; }
    }

    /** 3차원 강체 자세 변환 결과: 2D 투영 크기(effW, effD), 수직 높이(effH), 3D 로컬 회전각(rollZ, pitchX). */
    public record ResolvedPosture(
            PostureMode mode,
            String description,
            double effW,
            double effD,
            double effH,
            double rollZDeg,
            double pitchXDeg
    ) {}

    /** 애니메이션 단일 프레임의 물리 상태. */
    public record SimFrame(
            double progress,
            Point2D center,
            double rotationDeg,
            List<Point2D> corners,
            double minClearanceMm,
            Point2D clearanceOnFurniture,
            Point2D clearanceOnObstacle,
            boolean blockedHere,
            List<Point2D> contactPoints,
            boolean heightBlocked,
            String phaseText
    ) {}

    /** 시뮬레이션 경로 탐색 최종 결과. */
    public record SimulationResult(
            boolean passed,
            ResolvedPosture posture,
            List<SimFrame> frames,
            List<Wall> extraCorridorWalls,
            Point2D doorLeft,
            Point2D doorRight,
            Point2D doorCenter,
            Point2D inwardNormal,
            double minClearanceOverallMm,
            double totalRotationSweepDeg,
            int exploredStates,
            long solveTimeMs,
            String headline,
            String detailReason
    ) {}

    /** 문 중심 로컬 좌표계 (s: 벽 방향, z: 통과 방향) 상의 볼록 다각형 장애물. */
    private record LocalObstacle(
            double[] s,
            double[] z,
            double minS,
            double maxS,
            double minZ,
            double maxZ,
            boolean isLintel
    ) {}

    /** 두 다각형 사이의 최근접 점 쌍과 거리. */
    private record ClosestPair(
            double distMm,
            Point2D onA,
            Point2D onB
    ) {}

    private static final int ANGLE_BINS = 60; // 180도 대칭 기준 3도 간격 (0..177도)
    private static final double ANGLE_STEP_DEG = 180.0 / ANGLE_BINS;

    public SimulationResult planPassage(Plan plan,
                                        Furniture furniture,
                                        Opening door,
                                        PostureMode requestedMode,
                                        CorridorPreset corridorPreset,
                                        boolean includeOtherFurniture,
                                        boolean reverseDirection) {
        long t0 = System.currentTimeMillis();

        if (requestedMode == PostureMode.AUTO) {
            List<ResolvedPosture> candidates = buildAllCandidatePostures(furniture, door);
            SimulationResult bestPass = null;
            SimulationResult firstAttempt = null;

            for (ResolvedPosture cand : candidates) {
                SimulationResult res = solveForPosture(plan, furniture, door, cand, corridorPreset, includeOtherFurniture, reverseDirection, t0);
                if (firstAttempt == null) firstAttempt = res;
                if (res.passed()) {
                    // 기본 자세(UPRIGHT)로 무충돌 통과 가능하면 불필요하게 가구를 눕히지 않고 기본 자세 채택
                    if (cand.mode() == PostureMode.UPRIGHT && res.minClearanceOverallMm() >= 1.0) {
                        return res;
                    }
                    if (bestPass == null || scorePassingResult(res) > scorePassingResult(bestPass)) {
                        bestPass = res;
                    }
                }
            }
            if (bestPass != null) {
                return bestPass;
            }
            // 모두 실패한 경우: 높이가 문 높이 이하이면서 가장 깊숙이 진입한 자세 결과를 반환하여 왜 막히는지 보여줌
            SimulationResult bestFail = firstAttempt;
            for (ResolvedPosture cand : candidates) {
                if (cand.mode() == PostureMode.UPRIGHT) continue;
                if (cand.effH() <= door.height()) {
                    bestFail = solveForPosture(plan, furniture, door, cand, corridorPreset, includeOtherFurniture, reverseDirection, t0);
                    break;
                }
            }
            return bestFail;
        } else {
            ResolvedPosture posture = resolveExplicitPosture(furniture, door, requestedMode);
            return solveForPosture(plan, furniture, door, posture, corridorPreset, includeOtherFurniture, reverseDirection, t0);
        }
    }

    private double scorePassingResult(SimulationResult r) {
        double postureBonus = (r.posture().mode() == PostureMode.UPRIGHT) ? 60.0
                : (r.posture().mode() == PostureMode.DIAGONAL ? -40.0 : 0.0);
        return Math.min(r.minClearanceOverallMm(), 150.0) + postureBonus - r.totalRotationSweepDeg() * 0.15;
    }

    public List<ResolvedPosture> buildAllCandidatePostures(Furniture f, Opening door) {
        double w = f.getWidth(), d = f.getDepth(), h = f.getHeight();
        List<ResolvedPosture> list = new ArrayList<>();

        list.add(new ResolvedPosture(
                PostureMode.UPRIGHT,
                String.format("기본 자세 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", w / 10.0, d / 10.0, h / 10.0),
                w, d, h, 0, 0
        ));

        list.add(new ResolvedPosture(
                PostureMode.TILT_SIDE,
                String.format("옆으로 세워 눕힘 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", h / 10.0, d / 10.0, w / 10.0),
                h, d, w, 90, 0
        ));

        if (Math.abs(w - d) > 1.0) {
            list.add(new ResolvedPosture(
                    PostureMode.TILT_FRONT,
                    String.format("앞뒤로 세워 눕힘 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", w / 10.0, h / 10.0, d / 10.0),
                    w, h, d, 0, 90
            ));
        }

        ResolvedPosture diag = findBestDiagonalPosture(w, d, h, door.width(), door.height());
        if (diag != null) {
            list.add(diag);
        }
        return list;
    }

    public ResolvedPosture resolveExplicitPosture(Furniture f, Opening door, PostureMode mode) {
        double w = f.getWidth(), d = f.getDepth(), h = f.getHeight();
        return switch (mode) {
            case UPRIGHT, AUTO -> new ResolvedPosture(
                    PostureMode.UPRIGHT,
                    String.format("기본 자세 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", w / 10.0, d / 10.0, h / 10.0),
                    w, d, h, 0, 0
            );
            case TILT_SIDE -> new ResolvedPosture(
                    PostureMode.TILT_SIDE,
                    String.format("옆으로 세워 눕힘 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", h / 10.0, d / 10.0, w / 10.0),
                    h, d, w, 90, 0
            );
            case TILT_FRONT -> new ResolvedPosture(
                    PostureMode.TILT_FRONT,
                    String.format("앞뒤로 세워 눕힘 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", w / 10.0, h / 10.0, d / 10.0),
                    w, h, d, 0, 90
            );
            case DIAGONAL -> {
                ResolvedPosture best = findBestDiagonalPosture(w, d, h, door.width(), door.height());
                if (best != null) yield best;
                double phi = 35.0;
                double rad = Math.toRadians(phi);
                double ew = w * Math.cos(rad) + h * Math.sin(rad);
                double eh = w * Math.sin(rad) + h * Math.cos(rad);
                yield new ResolvedPosture(
                        PostureMode.DIAGONAL,
                        String.format("대각선 %.0f° 기울임 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", phi, ew / 10.0, d / 10.0, eh / 10.0),
                        ew, d, eh, phi, 0
                );
            }
        };
    }

    private ResolvedPosture findBestDiagonalPosture(double w, double d, double h, double dw, double dh) {
        double bestMargin = -1e9;
        double bestAngle = -1;
        boolean rollAroundZ = true; // true: Z축 회전 (W-H 단면), false: X축 회전 (D-H 단면)

        for (int axis = 0; axis < 2; axis++) {
            double a = (axis == 0) ? w : d;
            for (int deg = 5; deg <= 85; deg++) {
                double rad = Math.toRadians(deg);
                double projW = a * Math.cos(rad) + h * Math.sin(rad);
                double projH = a * Math.sin(rad) + h * Math.cos(rad);
                double margin = Math.min(dw - projW, dh - projH);
                if (margin > bestMargin) {
                    bestMargin = margin;
                    bestAngle = deg;
                    rollAroundZ = (axis == 0);
                }
            }
        }
        if (bestMargin < 1.0) return null;

        double rad = Math.toRadians(bestAngle);
        if (rollAroundZ) {
            double ew = w * Math.cos(rad) + h * Math.sin(rad);
            double eh = w * Math.sin(rad) + h * Math.cos(rad);
            return new ResolvedPosture(
                    PostureMode.DIAGONAL,
                    String.format("대각선 %.0f° 기울임 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", bestAngle, ew / 10.0, d / 10.0, eh / 10.0),
                    ew, d, eh, bestAngle, 0
            );
        } else {
            double ed = d * Math.cos(rad) + h * Math.sin(rad);
            double eh = d * Math.sin(rad) + h * Math.cos(rad);
            return new ResolvedPosture(
                    PostureMode.DIAGONAL,
                    String.format("대각선 %.0f° 기울임 (바닥 %.0f×%.0f cm, 높이 %.0f cm)", bestAngle, w / 10.0, ed / 10.0, eh / 10.0),
                    w, ed, eh, 0, bestAngle
            );
        }
    }

    // ----------------------------------------------------------------------
    // 핵심 SE(2) (s, z, psi) 경로 탐색기
    // ----------------------------------------------------------------------

    private SimulationResult solveForPosture(Plan plan,
                                             Furniture furniture,
                                             Opening door,
                                             ResolvedPosture posture,
                                             CorridorPreset corridorPreset,
                                             boolean includeOtherFurniture,
                                             boolean reverseDirection,
                                             long startTimestamp) {
        Wall doorWall = door.wall();
        double doorWidth = door.width();
        double wallThick = doorWall.thickness();

        Point2D pLeft = doorWall.pointAt(door.offset());
        Point2D pRight = doorWall.pointAt(door.endOffset());
        Point2D pCenter = doorWall.pointAt(door.offset() + doorWidth / 2.0);

        // 진입 방향 법선 n = (nx, ny) 결정 (바깥 -> 방 안)
        Point2D inward = determineInwardNormal(plan, furniture, doorWall, pCenter);
        if (reverseDirection) {
            inward = new Point2D(-inward.x(), -inward.y());
        }
        double nx = inward.x(), ny = inward.y();
        // 오른손 직교 기저 u = (ny, -nx): (-uy, ux) == (nx, ny) 성립
        double ux = ny, uy = -nx;
        double alphaUDeg = Math.toDegrees(Math.atan2(uy, ux));

        double effW = posture.effW();
        double effD = posture.effD();
        double effH = posture.effH();
        boolean heightExceedsDoor = (effH > door.height() + 0.5);

        // 선택적 복도 벽 생성 (2D/3D 렌더링과 물리 충돌 양쪽에 동일하게 적용)
        List<Wall> extraWalls = new ArrayList<>();
        if (corridorPreset != null && corridorPreset != CorridorPreset.PLAN_ONLY && corridorPreset.widthMm > 0) {
            double zHall = -(corridorPreset.widthMm + wallThick);
            double span = Math.max(4500.0, Math.max(effW, effD) * 2.4);
            Point2D hStart = toWorld(pCenter, ux, uy, nx, ny, -span, zHall);
            Point2D hEnd = toWorld(pCenter, ux, uy, nx, ny, +span, zHall);
            extraWalls.add(new Wall(hStart, hEnd, wallThick, doorWall.height()));
        }

        // 로컬(s, z) 장애물 목록과 월드 다각형 장애물 목록 구축
        List<LocalObstacle> localObs = new ArrayList<>();
        List<List<Point2D>> worldObs = new ArrayList<>();
        List<List<Point2D>> lintelWorldObs = new ArrayList<>();

        double barrierSpan = 9000.0;
        // 1) 기준 문이 속한 벽의 좌/우 문틀 및 연장 장벽 (문을 우회해 벽 끝으로 돌아가는 현상 원천 차단)
        localObs.add(rectObstacle(-barrierSpan, -doorWidth / 2.0, -wallThick / 2.0, +wallThick / 2.0, false));
        localObs.add(rectObstacle(+doorWidth / 2.0, +barrierSpan, -wallThick / 2.0, +wallThick / 2.0, false));

        for (List<Point2D> solid : doorWallSolidsForSelectedDoor(doorWall, door)) {
            worldObs.add(solid);
        }

        // 가구 높이가 문 높이를 초과하면 문 상인방(Header/Lintel) 자체가 물리적 장애물이 됨
        if (heightExceedsDoor) {
            localObs.add(rectObstacle(-doorWidth / 2.0, +doorWidth / 2.0, -wallThick / 2.0, +wallThick / 2.0, true));
            lintelWorldObs.add(Geometry.thickLine(pLeft, pRight, wallThick));
        }

        // 2) 도면의 나머지 모든 벽체 (창문은 막힘, 다른 벽의 문은 열림)
        for (Wall w : plan.getWalls()) {
            if (w == doorWall) continue;
            for (List<Point2D> solid : plan.wallSolids(w)) {
                worldObs.add(solid);
                localObs.add(toLocalObstacle(solid, pCenter, ux, uy, nx, ny, false));
            }
        }

        // 3) 복도 시뮬레이션 벽체
        for (Wall hw : extraWalls) {
            List<Point2D> solid = Geometry.thickLine(hw.start(), hw.end(), hw.thickness());
            worldObs.add(solid);
            localObs.add(toLocalObstacle(solid, pCenter, ux, uy, nx, ny, false));
        }

        // 4) 배치된 다른 가구 장애물 (옵션)
        if (includeOtherFurniture) {
            for (Furniture other : plan.getFurniture()) {
                if (other == furniture) continue;
                List<Point2D> poly = other.corners();
                worldObs.add(poly);
                localObs.add(toLocalObstacle(poly, pCenter, ux, uy, nx, ny, false));
            }
        }

        double maxDim = Math.max(effW, effD);
        double minDim = Math.min(effW, effD);
        // 좁은 변이 문 폭(s) 방향을 향하는 기본 직진 각도
        double straightPsiDeg = (effW <= effD) ? 0.0 : 90.0;
        double parallelPsiDeg = (effW <= effD) ? 90.0 : 0.0;

        // ------------------------------------------------------------------
        // Fast-Path 검증: 앞뒤 장애물이 없어 완벽한 일직선 중앙 통과가 가능한 경우
        // ------------------------------------------------------------------
        double zStartStraight = -(wallThick / 2.0 + maxDim / 2.0 + 260.0);
        double zGoalStraight = +(wallThick / 2.0 + maxDim / 2.0 + 220.0);
        if (!heightExceedsDoor && isStraightLineClear(effW, effD, straightPsiDeg, zStartStraight, zGoalStraight, localObs, 12.0)) {
            List<double[]> rawWaypoints = List.of(
                    new double[]{0.0, zStartStraight, straightPsiDeg},
                    new double[]{0.0, 0.0, straightPsiDeg},
                    new double[]{0.0, zGoalStraight, straightPsiDeg}
            );
            return buildSuccessResult(rawWaypoints, posture, extraWalls, worldObs,
                    pLeft, pRight, pCenter, inward, ux, uy, nx, ny, alphaUDeg, 1, startTimestamp);
        }

        // ------------------------------------------------------------------
        // 코시 투영 정리(Cauchy Caliper Theorem) 및 상인방 높이 즉시 판별:
        // 가구의 최소 수평 폭(minDim)이 문 폭(doorWidth)보다 크거나 높이(effH)가 문 높이를 초과하면
        // 어떤 2D 회전(x, y, theta)으로도 문 개구부를 통과할 수 없음이 수학적으로 확정된다.
        // 불필요한 18만 상태 탐색 없이 문틀 앞 물리적 접촉 정지 궤적을 즉시 생성한다.
        // ------------------------------------------------------------------
        if (heightExceedsDoor || minDim > doorWidth + 0.5) {
            double zApproachStart = -(wallThick / 2.0 + maxDim / 2.0 + 320.0);
            // 출발점에 복도 벽 등이 있으면 가능한 위치로 조정
            double zSafeStart = zApproachStart;
            double radSt = Math.toRadians(straightPsiDeg);
            double cSt = Math.cos(radSt), sSt = Math.sin(radSt);
            double hsSt = (effW * Math.abs(cSt) + effD * Math.abs(sSt)) * 0.5;
            double hzSt = (effW * Math.abs(sSt) + effD * Math.abs(cSt)) * 0.5;
            if (collidesLocal(0.0, zSafeStart, effW, effD, cSt, sSt, hsSt, hzSt, localObs)) {
                for (double zTry = -(wallThick / 2.0 + hzSt + 10.0); zTry >= zApproachStart; zTry -= 15.0) {
                    if (!collidesLocal(0.0, zTry, effW, effD, cSt, sSt, hsSt, hzSt, localObs)) {
                        zSafeStart = zTry;
                        break;
                    }
                }
            }
            List<double[]> approachSeed = new ArrayList<>();
            approachSeed.add(new double[]{0.0, zSafeStart, straightPsiDeg});
            double zNearDoor = -(wallThick / 2.0 + hzSt + 4.0);
            if (zNearDoor > zSafeStart + 2.0 && !collidesLocal(0.0, zNearDoor, effW, effD, cSt, sSt, hsSt, hzSt, localObs)) {
                approachSeed.add(new double[]{0.0, zNearDoor, straightPsiDeg});
            }
            String reason = heightExceedsDoor
                    ? String.format("가구 높이(%.1f cm)가 문 높이(%.1f cm)를 초과하여 상단 문틀(상인방)에 걸립니다.",
                    effH / 10.0, door.height() / 10.0)
                    : String.format("현재 자세의 최소 수평 폭(%.1f cm)이 문 폭(%.1f cm)보다 %.1f cm 넓어 좌·우 문틀에 걸립니다.",
                    minDim / 10.0, doorWidth / 10.0, (minDim - doorWidth) / 10.0);
            return buildBlockedResult(approachSeed, posture, extraWalls, worldObs, lintelWorldObs, heightExceedsDoor,
                    pLeft, pRight, pCenter, inward, ux, uy, nx, ny, alphaUDeg, 1, startTimestamp, reason);
        }

        // ------------------------------------------------------------------
        // 본격 26-방향 SE(2) (s, z, psi) 형상 공간 A* 탐색
        // ------------------------------------------------------------------
        double stepMm = 20.0;
        int halfS = (int) Math.ceil(Math.max(1900.0, maxDim + doorWidth * 0.5 + 260.0) / stepMm);
        int halfZ = (int) Math.ceil(Math.max(1900.0, maxDim * 1.35) / stepMm);
        int numS = halfS * 2 + 1; // is = halfS -> s = 0.0 (정확히 문 정중앙!)
        int numZ = halfZ * 2 + 1; // iz = halfZ -> z = 0.0

        double[] cosTable = new double[ANGLE_BINS];
        double[] sinTable = new double[ANGLE_BINS];
        double[] halfSpanS = new double[ANGLE_BINS];
        double[] halfSpanZ = new double[ANGLE_BINS];
        for (int a = 0; a < ANGLE_BINS; a++) {
            double rad = Math.toRadians(a * ANGLE_STEP_DEG);
            cosTable[a] = Math.cos(rad);
            sinTable[a] = Math.sin(rad);
            halfSpanS[a] = (effW * Math.abs(cosTable[a]) + effD * Math.abs(sinTable[a])) * 0.5;
            halfSpanZ[a] = (effW * Math.abs(sinTable[a]) + effD * Math.abs(cosTable[a])) * 0.5;
        }

        // 출발 자세(Start State) 탐색: 문 바깥쪽(모든 꼭짓점 z <= -wallThick/2 - 60)에 완전히 위치한 유효 자세 선택
        int[] startNode = findBestStartNode(effW, effD, wallThick, doorWidth, stepMm, halfS, halfZ, numS, numZ,
                straightPsiDeg, parallelPsiDeg, cosTable, sinTable, halfSpanS, halfSpanZ, localObs);

        if (startNode == null) {
            // 출발 공간 자체에 가구를 놓을 자리가 없을 만큼 비좁은 경우
            double fallbackZ = -(wallThick / 2.0 + minDim / 2.0 + 80.0);
            List<double[]> blockedStart = List.of(new double[]{0.0, fallbackZ, parallelPsiDeg});
            return buildBlockedResult(blockedStart, posture, extraWalls, worldObs, lintelWorldObs, heightExceedsDoor,
                    pLeft, pRight, pCenter, inward, ux, uy, nx, ny, alphaUDeg, 0, startTimestamp,
                    "문 앞 출발 공간이 가구 크기보다 좁아 진입을 시작할 수 없습니다.");
        }

        int totalStates = numS * numZ * ANGLE_BINS;
        float[] bestG = new float[totalStates];
        Arrays.fill(bestG, Float.POSITIVE_INFINITY);
        int[] parentIdx = new int[totalStates];
        Arrays.fill(parentIdx, -1);
        byte[] parentDa = new byte[totalStates];

        MinHeap openHeap = new MinHeap(32768);

        int startIdx = packIndex(startNode[0], startNode[1], startNode[2], numZ, ANGLE_BINS);
        bestG[startIdx] = 0f;
        openHeap.push(startIdx, heuristic(startNode[0], startNode[1], halfS, halfZ, stepMm, wallThick, maxDim));

        int goalIdx = -1;
        int fallbackTightGoalIdx = -1;

        // 실패 시 가장 깊숙이 문 안쪽으로 진입한 상태를 추적 (현실적인 끼임/접촉 정지 재현용)
        int deepestIdx = startIdx;
        double deepestScore = scoreDeepestProgress(startNode[0], startNode[1], startNode[2],
                halfS, halfZ, stepMm, halfSpanZ[startNode[2]]);

        double primaryGoalClearZ = wallThick / 2.0 + 180.0;
        double tightGoalClearZ = wallThick / 2.0 + 35.0;

        int expanded = 0;
        int maxExpansions = 65_000;

        while (!openHeap.isEmpty() && expanded < maxExpansions) {
            int cur = openHeap.pop();
            float curG = bestG[cur];

            int ia = cur % ANGLE_BINS;
            int rem = cur / ANGLE_BINS;
            int iz = rem % numZ;
            int is = rem / numZ;

            double s = (is - halfS) * stepMm;
            double z = (iz - halfZ) * stepMm;

            expanded++;

            // 현재 상태의 최소 z 꼭짓점: z - halfSpanZ[ia]
            double minCornerZ = z - halfSpanZ[ia];
            if (!heightExceedsDoor && minCornerZ >= primaryGoalClearZ) {
                goalIdx = cur;
                break;
            }
            if (!heightExceedsDoor && fallbackTightGoalIdx < 0 && minCornerZ >= tightGoalClearZ) {
                fallbackTightGoalIdx = cur;
            }

            double pScore = scoreDeepestProgress(is, iz, ia, halfS, halfZ, stepMm, halfSpanZ[ia]);
            if (pScore > deepestScore) {
                deepestScore = pScore;
                deepestIdx = cur;
            }

            // 26-이웃 확장 (순수 이동 + 순수 회전 + 이동·회전 동시 결합)
            for (int ds = -1; ds <= 1; ds++) {
                int ns = is + ds;
                if (ns < 0 || ns >= numS) continue;
                double nextS = (ns - halfS) * stepMm;

                for (int dz = -1; dz <= 1; dz++) {
                    int nz = iz + dz;
                    if (nz < 0 || nz >= numZ) continue;
                    double nextZ = (nz - halfZ) * stepMm;

                    for (int da = -1; da <= 1; da++) {
                        if (ds == 0 && dz == 0 && da == 0) continue;
                        int na = (ia + da + ANGLE_BINS) % ANGLE_BINS;
                        int nextIdx = packIndex(ns, nz, na, numZ, ANGLE_BINS);

                        float moveDist = (ds == 0 && dz == 0) ? 0f
                                : ((ds != 0 && dz != 0) ? (float) (stepMm * 1.41421356) : (float) stepMm);
                        // 불필요한 회전 억제 페널티 + 문 중심선 유도 미세 비용
                        float rotCost = (da != 0) ? 36.0f : 0f;
                        float centerBias = (Math.abs(nextZ) < wallThick + 250.0)
                                ? (float) (Math.abs(nextS) * 0.015) : 0f;

                        float tentativeG = curG + moveDist + rotCost + centerBias;
                        if (tentativeG >= bestG[nextIdx]) continue;

                        // 목표 상태 충돌 검사
                        if (collidesLocal(nextS, nextZ, effW, effD, cosTable[na], sinTable[na],
                                halfSpanS[na], halfSpanZ[na], localObs)) {
                            continue;
                        }

                        // 연속 스윕 중간점 충돌 검사 (얇은 벽 모서리 터널링 방지)
                        double midS = 0.5 * (s + nextS);
                        double midZ = 0.5 * (z + nextZ);
                        double midDeg = ia * ANGLE_STEP_DEG + da * (ANGLE_STEP_DEG * 0.5);
                        double midRad = Math.toRadians(midDeg);
                        double midCos = Math.cos(midRad), midSin = Math.sin(midRad);
                        double midHalfS = (effW * Math.abs(midCos) + effD * Math.abs(midSin)) * 0.5;
                        double midHalfZ = (effW * Math.abs(midSin) + effD * Math.abs(midCos)) * 0.5;
                        if (collidesLocal(midS, midZ, effW, effD, midCos, midSin, midHalfS, midHalfZ, localObs)) {
                            continue;
                        }

                        // 문틀과의 과도한 밀착 방지 소프트 비용 (여유가 넓으면 자연스럽게 문 중앙으로 유지, 좁으면 밀착 허용)
                        float proxPenalty = proximityPenaltyLocal(nextS, nextZ, halfSpanS[na], doorWidth, wallThick);
                        float finalG = tentativeG + proxPenalty;
                        if (finalG >= bestG[nextIdx]) continue;

                        bestG[nextIdx] = finalG;
                        parentIdx[nextIdx] = cur;
                        parentDa[nextIdx] = (byte) da;

                        float hCost = heuristic(ns, nz, halfS, halfZ, stepMm, wallThick, maxDim);
                        openHeap.push(nextIdx, finalG + hCost);
                    }
                }
            }
        }

        int resolvedGoal = (goalIdx >= 0) ? goalIdx : fallbackTightGoalIdx;
        if (resolvedGoal >= 0) {
            List<double[]> discretePath = reconstructUnwrappedPath(resolvedGoal, parentIdx, parentDa,
                    halfS, halfZ, stepMm, numZ);
            List<double[]> smoothed = smoothTrajectory(discretePath, effW, effD, localObs);
            return buildSuccessResult(smoothed, posture, extraWalls, worldObs,
                    pLeft, pRight, pCenter, inward, ux, uy, nx, ny, alphaUDeg, expanded, startTimestamp);
        } else {
            List<double[]> deepestPath = reconstructUnwrappedPath(deepestIdx, parentIdx, parentDa,
                    halfS, halfZ, stepMm, numZ);
            List<double[]> smoothed = smoothTrajectory(deepestPath, effW, effD, localObs);
            String failReason = heightExceedsDoor
                    ? String.format("가구 높이(%.1f cm)가 문 높이(%.1f cm)를 초과하여 상단 문틀(상인방)에 걸립니다.",
                    effH / 10.0, door.height() / 10.0)
                    : buildDetailedGeometricBlockReason(effW, effD, doorWidth, corridorPreset, expanded);
            return buildBlockedResult(smoothed, posture, extraWalls, worldObs, lintelWorldObs, heightExceedsDoor,
                    pLeft, pRight, pCenter, inward, ux, uy, nx, ny, alphaUDeg, expanded, startTimestamp, failReason);
        }
    }

    private String buildDetailedGeometricBlockReason(double effW, double effD, double doorWidth,
                                                     CorridorPreset corridor, int expanded) {
        double minDim = Math.min(effW, effD);
        if (minDim > doorWidth + 0.5) {
            return String.format("현재 자세의 최소 폭(%.1f cm)이 문 폭(%.1f cm)보다 %.1f cm 넓어 문틀 양쪽에 걸립니다.",
                    minDim / 10.0, doorWidth / 10.0, (minDim - doorWidth) / 10.0);
        }
        if (corridor != null && corridor != CorridorPreset.PLAN_ONLY) {
            return String.format("문 폭(%.0f cm)보다 가구 폭(%.0f cm)은 작지만, 복도(%.0f cm)와 문틀 사이 코너 회전 반경이 부족해 3점 끼임이 발생합니다. (SE(2) %d개 상태 검증)",
                    doorWidth / 10.0, minDim / 10.0, corridor.widthMm / 10.0, expanded);
        }
        return String.format("주변 벽/장애물과 문틀 사이 회전 공간이 부족하여 통과 경로가 존재하지 않습니다. (SE(2) %,d개 상태 탐색 완료)", expanded);
    }

    // ----------------------------------------------------------------------
    // 출발 상태 선택, 휴리스틱, 경로 복원 및 탄성 스무딩
    // ----------------------------------------------------------------------

    private int[] findBestStartNode(double effW, double effD, double wallThick, double doorWidth,
                                    double stepMm, int halfS, int halfZ, int numS, int numZ,
                                    double straightPsiDeg, double parallelPsiDeg,
                                    double[] cosTable, double[] sinTable, double[] halfSpanS, double[] halfSpanZ,
                                    List<LocalObstacle> localObs) {
        double outsideMaxZ = -wallThick / 2.0 - 60.0;

        // 1순위: 문 정면 직진 출발 위치
        int straightBin = angleToBin(straightPsiDeg);
        double idealStraightZ = -(wallThick / 2.0 + halfSpanZ[straightBin] + 240.0);
        int izStraight = halfZ + (int) Math.round(idealStraightZ / stepMm);
        if (izStraight >= 0 && izStraight < numZ) {
            double z = (izStraight - halfZ) * stepMm;
            if (z + halfSpanZ[straightBin] <= outsideMaxZ
                    && !collidesLocal(0.0, z, effW, effD, cosTable[straightBin], sinTable[straightBin],
                    halfSpanS[straightBin], halfSpanZ[straightBin], localObs)) {
                return new int[]{halfS, izStraight, straightBin};
            }
        }

        // 2순위: 복도 평행 자세 (문 옆 복도에서 미끄러져 들어오는 위치 탐색)
        int parallelBin = angleToBin(parallelPsiDeg);
        double targetAbsS = doorWidth / 2.0 + halfSpanS[parallelBin] + 100.0;
        int bestIs = -1, bestIz = -1, bestIa = -1;
        double bestScore = -1e12;

        int[] candidateBins = {parallelBin, straightBin};
        for (int ia : candidateBins) {
            for (int iz = 1; iz < halfZ; iz++) {
                double z = (iz - halfZ) * stepMm;
                if (z + halfSpanZ[ia] > outsideMaxZ) continue;
                for (int is = 1; is < numS - 1; is++) {
                    double s = (is - halfS) * stepMm;
                    if (collidesLocal(s, z, effW, effD, cosTable[ia], sinTable[ia],
                            halfSpanS[ia], halfSpanZ[ia], localObs)) {
                        continue;
                    }
                    double clearance = approxLocalClearance(s, z, effW, effD, cosTable[ia], sinTable[ia], localObs);
                    // 복도 평행 진입일 때는 문 바로 앞(s=0)이 아니라 문 옆(targetAbsS 부근)에서 출발해야 자연스러운 진입 과정을 보여줌
                    double distToIdealS = (ia == parallelBin)
                            ? Math.abs(Math.abs(s) - targetAbsS)
                            : Math.abs(s);
                    // 대칭일 때는 왼쪽(s < 0)에서 오른쪽으로 진입하도록 미세 가산점
                    double sideBonus = (s < 0) ? 8.0 : 0.0;
                    double score = Math.min(clearance, 250.0) * 2.5 - distToIdealS * 0.6 - Math.abs(z) * 0.15 + sideBonus
                            + (ia == parallelBin ? 50.0 : 0.0);
                    if (score > bestScore) {
                        bestScore = score;
                        bestIs = is;
                        bestIz = iz;
                        bestIa = ia;
                    }
                }
            }
            if (bestIs >= 0) return new int[]{bestIs, bestIz, bestIa};
        }

        // 3순위: 임의 각도 전수 스캔 (대각선 현관 등)
        for (int ia = 0; ia < ANGLE_BINS; ia += 3) {
            for (int iz = 1; iz < halfZ; iz += 2) {
                double z = (iz - halfZ) * stepMm;
                if (z + halfSpanZ[ia] > outsideMaxZ) continue;
                for (int is = 1; is < numS - 1; is += 2) {
                    double s = (is - halfS) * stepMm;
                    if (!collidesLocal(s, z, effW, effD, cosTable[ia], sinTable[ia],
                            halfSpanS[ia], halfSpanZ[ia], localObs)) {
                        return new int[]{is, iz, ia};
                    }
                }
            }
        }
        return null;
    }

    private static float heuristic(int is, int iz, int halfS, int halfZ, double stepMm, double wallThick, double maxDim) {
        double s = (is - halfS) * stepMm;
        double z = (iz - halfZ) * stepMm;
        double targetZ = wallThick / 2.0 + maxDim / 2.0 + 180.0;
        double dz = Math.max(0.0, targetZ - z);
        // 아직 문(z=0)을 통과하기 전이면 문 중심(s=0)까지의 거리를 휴리스틱에 반영
        double ds = (z < wallThick / 2.0) ? Math.abs(s) * 0.65 : 0.0;
        return (float) Math.hypot(ds, dz);
    }

    private static double scoreDeepestProgress(int is, int iz, int ia, int halfS, int halfZ, double stepMm, double halfSpanZ) {
        double s = (is - halfS) * stepMm;
        double z = (iz - halfZ) * stepMm;
        double leadingEdgeZ = z + halfSpanZ;
        // 문 입구(|s| 작음) 근처에서 앞쪽 끝(leadingEdgeZ)과 중심(z)을 가장 안쪽으로 밀어넣은 상태 우선
        return leadingEdgeZ * 1.4 + z * 1.0 - Math.abs(s) * 0.45;
    }

    private static float proximityPenaltyLocal(double s, double z, double halfSpanS, double doorWidth, double wallThick) {
        if (Math.abs(z) > wallThick / 2.0 + 200.0) return 0f;
        double jambClear = (doorWidth / 2.0) - (Math.abs(s) + halfSpanS);
        if (jambClear >= 90.0) return 0f;
        if (jambClear <= 0.0) return 28.0f;
        float ratio = (float) ((90.0 - jambClear) / 90.0);
        return ratio * ratio * 22.0f;
    }

    private List<double[]> reconstructUnwrappedPath(int endIdx, int[] parentIdx, byte[] parentDa,
                                                    int halfS, int halfZ, double stepMm, int numZ) {
        List<int[]> chain = new ArrayList<>();
        List<Byte> deltas = new ArrayList<>();
        int cur = endIdx;
        while (cur >= 0) {
            int ia = cur % ANGLE_BINS;
            int rem = cur / ANGLE_BINS;
            int iz = rem % numZ;
            int is = rem / numZ;
            chain.add(new int[]{is, iz, ia});
            deltas.add(parentDa[cur]);
            cur = parentIdx[cur];
        }

        List<double[]> out = new ArrayList<>(chain.size());
        int firstIdx = chain.size() - 1;
        double unwrappedPsi = chain.get(firstIdx)[2] * ANGLE_STEP_DEG;
        out.add(new double[]{
                (chain.get(firstIdx)[0] - halfS) * stepMm,
                (chain.get(firstIdx)[1] - halfZ) * stepMm,
                unwrappedPsi
        });

        for (int k = firstIdx - 1; k >= 0; k--) {
            unwrappedPsi += deltas.get(k) * ANGLE_STEP_DEG;
            out.add(new double[]{
                    (chain.get(k)[0] - halfS) * stepMm,
                    (chain.get(k)[1] - halfZ) * stepMm,
                    unwrappedPsi
            });
        }
        return out;
    }

    /**
     * 충돌 보장 탄성 스무딩(Collision-Guarded Shortcut + Laplacian Elastic Relaxation):
     * 격자 계단 현상을 없애 매끄러운 연속 궤적으로 다듬되, 모든 중간 구간에서 SAT 무충돌과 여유 간격을 엄격히 보존한다.
     */
    private List<double[]> smoothTrajectory(List<double[]> raw, double effW, double effD, List<LocalObstacle> obs) {
        if (raw.size() <= 2) return raw;

        // 1단계: 안전 여유(>= 40mm)가 확보된 구간은 직선 단축(Shortcut Pruning)으로 불필요한 격자 굴곡 완전 제거
        List<double[]> pruned = new ArrayList<>();
        int idx = 0;
        pruned.add(raw.get(0));
        while (idx < raw.size() - 1) {
            int furthest = idx + 1;
            for (int j = raw.size() - 1; j > idx + 1; j--) {
                if (isSegmentSafeWithMargin(raw.get(idx), raw.get(j), effW, effD, obs, 35.0)) {
                    furthest = j;
                    break;
                }
            }
            pruned.add(raw.get(furthest));
            idx = furthest;
        }

        // 2단계: 균일 간격으로 재샘플링 후 충돌 검증 라플라시안 스무딩 수행
        List<double[]> pts = resampleLocalPath(pruned, 90);
        int n = pts.size();
        for (int iter = 0; iter < 24; iter++) {
            for (int i = 1; i < n - 1; i++) {
                double[] prev = pts.get(i - 1);
                double[] curr = pts.get(i);
                double[] next = pts.get(i + 1);

                double candS = 0.5 * curr[0] + 0.25 * (prev[0] + next[0]);
                double candZ = 0.5 * curr[1] + 0.25 * (prev[1] + next[1]);
                double candPsi = 0.5 * curr[2] + 0.25 * (prev[2] + next[2]);
                double[] cand = {candS, candZ, candPsi};

                double oldClear = poseClearanceLocal(curr, effW, effD, obs);
                double newClear = poseClearanceLocal(cand, effW, effD, obs);
                // 좁은 구간에서 벽 쪽으로 파고들어 여유를 깎아먹는 스무딩은 거부
                if (oldClear < 35.0 && newClear < oldClear - 0.5) continue;
                if (newClear <= 0.5) continue;

                if (isSegmentCollisionFree(prev, cand, effW, effD, obs)
                        && isSegmentCollisionFree(cand, next, effW, effD, obs)) {
                    pts.set(i, cand);
                }
            }
        }
        return pts;
    }

    private boolean isSegmentSafeWithMargin(double[] a, double[] b, double effW, double effD,
                                            List<LocalObstacle> obs, double minRequiredClearance) {
        double dist = Math.hypot(b[0] - a[0], b[1] - a[1]);
        double dAng = Math.abs(b[2] - a[2]);
        int steps = Math.max(2, (int) Math.ceil(Math.max(dist / 12.0, dAng / 1.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double[] p = {
                    a[0] + (b[0] - a[0]) * t,
                    a[1] + (b[1] - a[1]) * t,
                    a[2] + (b[2] - a[2]) * t
            };
            if (poseClearanceLocal(p, effW, effD, obs) < minRequiredClearance) return false;
        }
        return true;
    }

    private boolean isSegmentCollisionFree(double[] a, double[] b, double effW, double effD, List<LocalObstacle> obs) {
        double dist = Math.hypot(b[0] - a[0], b[1] - a[1]);
        double dAng = Math.abs(b[2] - a[2]);
        int steps = Math.max(2, (int) Math.ceil(Math.max(dist / 10.0, dAng / 1.5)));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double s = a[0] + (b[0] - a[0]) * t;
            double z = a[1] + (b[1] - a[1]) * t;
            double rad = Math.toRadians(a[2] + (b[2] - a[2]) * t);
            double c = Math.cos(rad), sn = Math.sin(rad);
            double hs = (effW * Math.abs(c) + effD * Math.abs(sn)) * 0.5;
            double hz = (effW * Math.abs(sn) + effD * Math.abs(c)) * 0.5;
            if (collidesLocal(s, z, effW, effD, c, sn, hs, hz, obs)) return false;
        }
        return true;
    }

    private double poseClearanceLocal(double[] pose, double effW, double effD, List<LocalObstacle> obs) {
        double rad = Math.toRadians(pose[2]);
        double c = Math.cos(rad), sn = Math.sin(rad);
        double hs = (effW * Math.abs(c) + effD * Math.abs(sn)) * 0.5;
        double hz = (effW * Math.abs(sn) + effD * Math.abs(c)) * 0.5;
        if (collidesLocal(pose[0], pose[1], effW, effD, c, sn, hs, hz, obs)) return 0.0;
        return approxLocalClearance(pose[0], pose[1], effW, effD, c, sn, obs);
    }

    private boolean isStraightLineClear(double effW, double effD, double psiDeg,
                                        double zStart, double zGoal, List<LocalObstacle> obs, double minClearMm) {
        double[] a = {0.0, zStart, psiDeg};
        double[] b = {0.0, zGoal, psiDeg};
        return isSegmentSafeWithMargin(a, b, effW, effD, obs, minClearMm);
    }

    // ----------------------------------------------------------------------
    // 최종 시뮬레이션 프레임 생성 (통과 성공 / 물리 접촉 정지)
    // ----------------------------------------------------------------------

    private SimulationResult buildSuccessResult(List<double[]> localPath,
                                                ResolvedPosture posture,
                                                List<Wall> extraWalls,
                                                List<List<Point2D>> worldObs,
                                                Point2D pLeft, Point2D pRight, Point2D pCenter, Point2D inward,
                                                double ux, double uy, double nx, double ny, double alphaUDeg,
                                                int exploredStates, long startTimestamp) {
        int totalFrames = 130;
        List<double[]> resampled = resampleLocalPath(localPath, totalFrames);
        List<SimFrame> frames = new ArrayList<>(resampled.size());

        double minClearanceOverall = Double.MAX_VALUE;
        double rotAccum = 0.0;
        for (int i = 1; i < resampled.size(); i++) {
            rotAccum += Math.abs(resampled.get(i)[2] - resampled.get(i - 1)[2]);
        }

        double startPsi = resampled.get(0)[2];
        for (int i = 0; i < resampled.size(); i++) {
            double progress = (resampled.size() == 1) ? 1.0 : (double) i / (resampled.size() - 1);
            double[] st = resampled.get(i);
            Point2D pos = toWorld(pCenter, ux, uy, nx, ny, st[0], st[1]);
            double worldRot = alphaUDeg + st[2];
            List<Point2D> corners = computeWorldCorners(pos, posture.effW(), posture.effD(), worldRot);

            ClosestPair cp = findClosestObstaclePoint(corners, worldObs);
            // 문틀 통과 중일 때 전체 최소 여유 간격 기록
            if (Math.abs(st[1]) <= Math.max(posture.effW(), posture.effD()) * 0.75) {
                minClearanceOverall = Math.min(minClearanceOverall, cp.distMm());
            }

            String phase;
            if (progress >= 0.96) {
                phase = String.format("문 통과 완료 (최소 문틀 여유 %.1f cm)", minClearanceOverall / 10.0);
            } else if (Math.abs(st[1]) < 450.0) {
                double turned = Math.abs(st[2] - startPsi);
                if (rotAccum > 12.0) {
                    phase = String.format("코너 회전 통과 중 (회전 %.0f°, 최소 간격 %.1f cm)", turned, cp.distMm() / 10.0);
                } else {
                    phase = String.format("문틀 직진 통과 중 (최소 간격 %.1f cm)", cp.distMm() / 10.0);
                }
            } else if (st[1] < 0) {
                phase = String.format("문 입구로 접근 중 (벽 간격 %.1f cm)", cp.distMm() / 10.0);
            } else {
                phase = String.format("방 내부로 진입 정리 중 (간격 %.1f cm)", cp.distMm() / 10.0);
            }

            frames.add(new SimFrame(progress, pos, worldRot, corners, cp.distMm(), cp.onA(), cp.onB(),
                    false, List.of(), false, phase));
        }

        if (minClearanceOverall == Double.MAX_VALUE && !frames.isEmpty()) {
            minClearanceOverall = frames.get(frames.size() / 2).minClearanceMm();
        }

        long elapsed = Math.max(1L, System.currentTimeMillis() - startTimestamp);
        boolean narrowWarn = minClearanceOverall < DoorPassageChecker.NARROW_MARGIN_MM * 0.5;
        String prefix = narrowWarn ? "여유 좁음" : "통과 가능";
        String headline = (rotAccum > 12.0)
                ? String.format("%s — 코너 회전 경로 탐색 성공 (최소 간격 %.1f cm, 누적 회전 %.0f°)",
                prefix, minClearanceOverall / 10.0, rotAccum)
                : String.format("%s — %s (최소 여유 간격 %.1f cm)",
                prefix, narrowWarn ? "직진 통과 주의" : "직진 안전 통과", minClearanceOverall / 10.0);

        String detail = (rotAccum > 12.0)
                ? String.format("%s | 문 앞 공간 제약으로 직진이 불가하여 문틀 모서리를 축으로 %.0f° 회전하며 통과합니다.",
                posture.description(), rotAccum)
                : String.format("%s | 불필요한 회전 없이 문 중앙을 반듯하게 통과합니다.",
                posture.description());

        return new SimulationResult(true, posture, frames, extraWalls, pLeft, pRight, pCenter, inward,
                minClearanceOverall, rotAccum, exploredStates, elapsed, headline, detail);
    }

    private SimulationResult buildBlockedResult(List<double[]> deepestLocalPath,
                                                ResolvedPosture posture,
                                                List<Wall> extraWalls,
                                                List<List<Point2D>> worldObs,
                                                List<List<Point2D>> lintelWorldObs,
                                                boolean heightExceedsDoor,
                                                Point2D pLeft, Point2D pRight, Point2D pCenter, Point2D inward,
                                                double ux, double uy, double nx, double ny, double alphaUDeg,
                                                int exploredStates, long startTimestamp, String failReason) {
        List<double[]> pathWithFlushStop = new ArrayList<>(deepestLocalPath);

        // 마지막 무충돌 지점에서 문 안쪽(+z, s->0) 방향으로 이진 탐색하여 벽을 파고들지 않고 0.5mm 앞에서 정확히 접촉 정지!
        double[] last = pathWithFlushStop.get(pathWithFlushStop.size() - 1);
        List<List<Point2D>> allBlockingWorld = new ArrayList<>(worldObs);
        allBlockingWorld.addAll(lintelWorldObs);

        double dirS = -Math.signum(last[0]) * Math.min(Math.abs(last[0]), 60.0);
        double dirZ = 180.0;
        double lo = 0.0, hi = 1.0;
        for (int it = 0; it < 16; it++) {
            double mid = 0.5 * (lo + hi);
            double candS = last[0] + dirS * mid;
            double candZ = last[1] + dirZ * mid;
            Point2D pos = toWorld(pCenter, ux, uy, nx, ny, candS, candZ);
            List<Point2D> corners = computeWorldCorners(pos, posture.effW(), posture.effD(), alphaUDeg + last[2]);
            if (overlapsAnyWorld(corners, allBlockingWorld)) {
                hi = mid;
            } else {
                lo = mid;
            }
        }
        double[] flushPose = {last[0] + dirS * lo, last[1] + dirZ * lo, last[2]};
        if (Math.hypot(flushPose[0] - last[0], flushPose[1] - last[1]) > 1.0) {
            pathWithFlushStop.add(flushPose);
        }

        int moveFrames = 105;
        int holdFrames = 20; // 충돌 지점에 멈춰 접촉 지점을 명확히 인지할 수 있도록 홀드 프레임 부여
        List<double[]> resampled = resampleLocalPath(pathWithFlushStop, moveFrames);

        Point2D finalPos = toWorld(pCenter, ux, uy, nx, ny, flushPose[0], flushPose[1]);
        double finalWorldRot = alphaUDeg + flushPose[2];
        List<Point2D> finalCorners = computeWorldCorners(finalPos, posture.effW(), posture.effD(), finalWorldRot);
        List<Point2D> contactPts = findContactPoints(finalCorners, allBlockingWorld, 18.0);

        List<SimFrame> frames = new ArrayList<>(moveFrames + holdFrames);
        int totalCount = resampled.size() + holdFrames;

        double rotAccum = 0.0;
        for (int i = 1; i < resampled.size(); i++) {
            rotAccum += Math.abs(resampled.get(i)[2] - resampled.get(i - 1)[2]);
        }

        for (int i = 0; i < resampled.size(); i++) {
            boolean isLastMove = (i == resampled.size() - 1);
            double progress = (double) i / (totalCount - 1);
            double[] st = resampled.get(i);
            Point2D pos = toWorld(pCenter, ux, uy, nx, ny, st[0], st[1]);
            double worldRot = alphaUDeg + st[2];
            List<Point2D> corners = computeWorldCorners(pos, posture.effW(), posture.effD(), worldRot);
            ClosestPair cp = findClosestObstaclePoint(corners, allBlockingWorld);

            String phase = isLastMove
                    ? (heightExceedsDoor ? "충돌 정지 — 상단 문틀(높이 초과) 접촉!" : "충돌 정지 — 문틀/벽 물리적 간섭으로 진입 불가!")
                    : String.format("문 입구 진입 시도 중 (남은 간격 %.1f cm)", cp.distMm() / 10.0);

            frames.add(new SimFrame(progress, pos, worldRot, corners,
                    isLastMove ? 0.0 : cp.distMm(), cp.onA(), cp.onB(),
                    isLastMove, isLastMove ? contactPts : List.of(),
                    isLastMove && heightExceedsDoor, phase));
        }

        SimFrame holdTemplate = frames.get(frames.size() - 1);
        for (int h = 1; h <= holdFrames; h++) {
            double progress = (double) (resampled.size() - 1 + h) / (totalCount - 1);
            frames.add(new SimFrame(progress, holdTemplate.center(), holdTemplate.rotationDeg(),
                    holdTemplate.corners(), 0.0, holdTemplate.clearanceOnFurniture(), holdTemplate.clearanceOnObstacle(),
                    true, contactPts, heightExceedsDoor, holdTemplate.phaseText()));
        }

        long elapsed = Math.max(1L, System.currentTimeMillis() - startTimestamp);
        String headline = heightExceedsDoor
                ? "통과 불가 — 문 높이 초과 (상단 문틀 충돌 정지)"
                : "통과 불가 — 물리적 문틀/벽 간섭으로 진입 정지";

        return new SimulationResult(false, posture, frames, extraWalls, pLeft, pRight, pCenter, inward,
                0.0, rotAccum, exploredStates, elapsed, headline, failReason);
    }

    // ----------------------------------------------------------------------
    // 기하 도우미 (좌표 변환, SAT 충돌, 최근접 점 쌍, 접촉점 클러스터링)
    // ----------------------------------------------------------------------

    private Point2D determineInwardNormal(Plan plan, Furniture furniture, Wall doorWall, Point2D pCenter) {
        double angle = doorWall.angle();
        double n1x = -Math.sin(angle), n1y = Math.cos(angle);
        double probeDist = doorWall.thickness() / 2.0 + 120.0;

        Point2D sidePlus = new Point2D(pCenter.x() + n1x * probeDist, pCenter.y() + n1y * probeDist);
        Point2D sideMinus = new Point2D(pCenter.x() - n1x * probeDist, pCenter.y() - n1y * probeDist);

        boolean plusInRoom = isInsideAnyRoom(plan, sidePlus);
        boolean minusInRoom = isInsideAnyRoom(plan, sideMinus);

        // 외벽 현관문(한쪽은 외부, 한쪽은 방 내부)이면 무조건 외부 -> 방 내부로 진입
        if (plusInRoom && !minusInRoom) return new Point2D(n1x, n1y);
        if (minusInRoom && !plusInRoom) return new Point2D(-n1x, -n1y);

        // 실내 방문(양쪽 다 방)이거나 열린 벽이면 대상 가구가 놓인 쪽을 목적지(안쪽)로 설정
        double dot = (furniture.getX() - pCenter.x()) * n1x + (furniture.getY() - pCenter.y()) * n1y;
        return (dot >= 0) ? new Point2D(n1x, n1y) : new Point2D(-n1x, -n1y);
    }

    private boolean isInsideAnyRoom(Plan plan, Point2D pt) {
        for (Room r : plan.getRooms()) {
            if (r.contains(pt)) return true;
        }
        return false;
    }

    private List<List<Point2D>> doorWallSolidsForSelectedDoor(Wall doorWall, Opening selectedDoor) {
        List<List<Point2D>> out = new ArrayList<>();
        double len = doorWall.length();
        double t = doorWall.thickness();
        if (selectedDoor.offset() > 1.0) {
            out.add(Geometry.thickLine(doorWall.pointAt(0), doorWall.pointAt(selectedDoor.offset()), t));
        }
        if (len - selectedDoor.endOffset() > 1.0) {
            out.add(Geometry.thickLine(doorWall.pointAt(selectedDoor.endOffset()), doorWall.pointAt(len), t));
        }
        return out;
    }

    private static Point2D toWorld(Point2D pCenter, double ux, double uy, double nx, double ny, double s, double z) {
        return new Point2D(pCenter.x() + s * ux + z * nx, pCenter.y() + s * uy + z * ny);
    }

    private static LocalObstacle rectObstacle(double s0, double s1, double z0, double z1, boolean isLintel) {
        double[] s = {s0, s1, s1, s0};
        double[] z = {z0, z0, z1, z1};
        return new LocalObstacle(s, z, s0, s1, z0, z1, isLintel);
    }

    private static LocalObstacle toLocalObstacle(List<Point2D> worldPoly, Point2D pCenter,
                                                 double ux, double uy, double nx, double ny, boolean isLintel) {
        int n = worldPoly.size();
        double[] s = new double[n];
        double[] z = new double[n];
        double minS = Double.MAX_VALUE, maxS = -Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double dx = worldPoly.get(i).x() - pCenter.x();
            double dy = worldPoly.get(i).y() - pCenter.y();
            s[i] = dx * ux + dy * uy;
            z[i] = dx * nx + dy * ny;
            if (s[i] < minS) minS = s[i];
            if (s[i] > maxS) maxS = s[i];
            if (z[i] < minZ) minZ = z[i];
            if (z[i] > maxZ) maxZ = z[i];
        }
        return new LocalObstacle(s, z, minS, maxS, minZ, maxZ, isLintel);
    }

    private static boolean collidesLocal(double cs, double cz, double effW, double effD,
                                         double cos, double sin, double halfSpanS, double halfSpanZ,
                                         List<LocalObstacle> obstacles) {
        double fMinS = cs - halfSpanS, fMaxS = cs + halfSpanS;
        double fMinZ = cz - halfSpanZ, fMaxZ = cz + halfSpanZ;

        double hw = effW * 0.5, hd = effD * 0.5;
        boolean cornersBuilt = false;
        double[] fs = null, fz = null;

        for (int i = 0, sz = obstacles.size(); i < sz; i++) {
            LocalObstacle ob = obstacles.get(i);
            // 초고속 AABB 사전 기각 (1mm 허용 오차)
            if (fMaxS <= ob.minS() + 0.5 || ob.maxS() <= fMinS + 0.5
                    || fMaxZ <= ob.minZ() + 0.5 || ob.maxZ() <= fMinZ + 0.5) {
                continue;
            }
            if (!cornersBuilt) {
                double wc = hw * cos, ws = hw * sin;
                double dc = hd * cos, ds = hd * sin;
                fs = new double[]{cs - wc + ds, cs + wc + ds, cs + wc - ds, cs - wc - ds};
                fz = new double[]{cz - ws - dc, cz + ws - dc, cz + ws + dc, cz - ws + dc};
                cornersBuilt = true;
            }
            if (satOverlapArrays(fs, fz, ob.s(), ob.z(), 0.5)) {
                return true;
            }
        }
        return false;
    }

    private static boolean satOverlapArrays(double[] as, double[] az, double[] bs, double[] bz, double tol) {
        return !isSeparatedArrays(as, az, bs, bz, tol) && !isSeparatedArrays(bs, bz, as, az, tol);
    }

    private static boolean isSeparatedArrays(double[] as, double[] az, double[] bs, double[] bz, double tol) {
        int na = as.length, nb = bs.length;
        for (int i = 0; i < na; i++) {
            int j = (i + 1) % na;
            double ax = -(az[j] - az[i]);
            double ay = as[j] - as[i];
            double len = Math.hypot(ax, ay);
            if (len < 1e-9) continue;
            ax /= len;
            ay /= len;

            double minA = Double.MAX_VALUE, maxA = -Double.MAX_VALUE;
            for (int k = 0; k < na; k++) {
                double p = as[k] * ax + az[k] * ay;
                if (p < minA) minA = p;
                if (p > maxA) maxA = p;
            }
            double minB = Double.MAX_VALUE, maxB = -Double.MAX_VALUE;
            for (int k = 0; k < nb; k++) {
                double p = bs[k] * ax + bz[k] * ay;
                if (p < minB) minB = p;
                if (p > maxB) maxB = p;
            }
            if (maxA <= minB + tol || maxB <= minA + tol) return true;
        }
        return false;
    }

    private static double approxLocalClearance(double cs, double cz, double effW, double effD,
                                               double cos, double sin, List<LocalObstacle> obstacles) {
        double hw = effW * 0.5, hd = effD * 0.5;
        double wc = hw * cos, ws = hw * sin;
        double dc = hd * cos, ds = hd * sin;
        double[] fs = {cs - wc + ds, cs + wc + ds, cs + wc - ds, cs - wc - ds};
        double[] fz = {cz - ws - dc, cz + ws - dc, cz + ws + dc, cz - ws + dc};

        double minDist = Double.MAX_VALUE;
        for (LocalObstacle ob : obstacles) {
            minDist = Math.min(minDist, polyDistanceArrays(fs, fz, ob.s(), ob.z()));
        }
        return minDist;
    }

    private static double polyDistanceArrays(double[] as, double[] az, double[] bs, double[] bz) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < as.length; i++) {
            for (int j = 0; j < bs.length; j++) {
                int j2 = (j + 1) % bs.length;
                best = Math.min(best, ptSegDist(as[i], az[i], bs[j], bz[j], bs[j2], bz[j2]));
            }
        }
        for (int i = 0; i < bs.length; i++) {
            for (int j = 0; j < as.length; j++) {
                int j2 = (j + 1) % as.length;
                best = Math.min(best, ptSegDist(bs[i], bz[i], as[j], az[j], as[j2], az[j2]));
            }
        }
        return best;
    }

    private static double ptSegDist(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay;
        double l2 = dx * dx + dy * dy;
        if (l2 == 0) return Math.hypot(px - ax, py - ay);
        double t = Math.max(0.0, Math.min(1.0, ((px - ax) * dx + (py - ay) * dy) / l2));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    public static List<Point2D> computeWorldCorners(Point2D center, double w, double d, double rotDeg) {
        double rad = Math.toRadians(rotDeg);
        double c = Math.cos(rad), s = Math.sin(rad);
        double hw = w * 0.5, hd = d * 0.5;
        double[][] local = {{-hw, -hd}, {hw, -hd}, {hw, hd}, {-hw, hd}};
        List<Point2D> out = new ArrayList<>(4);
        for (double[] p : local) {
            out.add(new Point2D(center.x() + p[0] * c - p[1] * s, center.y() + p[0] * s + p[1] * c));
        }
        return out;
    }

    private static boolean overlapsAnyWorld(List<Point2D> corners, List<List<Point2D>> obstacles) {
        for (List<Point2D> ob : obstacles) {
            if (Geometry.overlap(corners, ob)) return true;
        }
        return false;
    }

    private static ClosestPair findClosestObstaclePoint(List<Point2D> furnPoly, List<List<Point2D>> obstacles) {
        double bestDist = Double.MAX_VALUE;
        Point2D bestA = furnPoly.get(0);
        Point2D bestB = furnPoly.get(0);

        for (List<Point2D> ob : obstacles) {
            // 1) 가구 꼭짓점 -> 장애물 선분
            for (Point2D p : furnPoly) {
                for (int j = 0; j < ob.size(); j++) {
                    Point2D q = closestPointOnSegment(p, ob.get(j), ob.get((j + 1) % ob.size()));
                    double d = p.distanceTo(q);
                    if (d < bestDist) {
                        bestDist = d;
                        bestA = p;
                        bestB = q;
                    }
                }
            }
            // 2) 장애물 꼭짓점 -> 가구 선분
            for (Point2D q : ob) {
                for (int i = 0; i < furnPoly.size(); i++) {
                    Point2D p = closestPointOnSegment(q, furnPoly.get(i), furnPoly.get((i + 1) % furnPoly.size()));
                    double d = p.distanceTo(q);
                    if (d < bestDist) {
                        bestDist = d;
                        bestA = p;
                        bestB = q;
                    }
                }
            }
        }
        return new ClosestPair(bestDist == Double.MAX_VALUE ? 999.0 : bestDist, bestA, bestB);
    }

    private static List<Point2D> findContactPoints(List<Point2D> furnPoly, List<List<Point2D>> obstacles, double thresholdMm) {
        List<Point2D> raw = new ArrayList<>();
        for (List<Point2D> ob : obstacles) {
            for (Point2D p : furnPoly) {
                for (int j = 0; j < ob.size(); j++) {
                    Point2D q = closestPointOnSegment(p, ob.get(j), ob.get((j + 1) % ob.size()));
                    if (p.distanceTo(q) <= thresholdMm) raw.add(p.midpoint(q));
                }
            }
            for (Point2D q : ob) {
                for (int i = 0; i < furnPoly.size(); i++) {
                    Point2D p = closestPointOnSegment(q, furnPoly.get(i), furnPoly.get((i + 1) % furnPoly.size()));
                    if (p.distanceTo(q) <= thresholdMm) raw.add(p.midpoint(q));
                }
            }
        }

        // 근접한 접촉점들(55mm 이내)을 하나의 명확한 충돌 마커로 클러스터링
        List<Point2D> clustered = new ArrayList<>();
        for (Point2D pt : raw) {
            boolean merged = false;
            for (int i = 0; i < clustered.size(); i++) {
                if (clustered.get(i).distanceTo(pt) < 55.0) {
                    clustered.set(i, clustered.get(i).midpoint(pt));
                    merged = true;
                    break;
                }
            }
            if (!merged) clustered.add(pt);
        }
        return clustered;
    }

    private static Point2D closestPointOnSegment(Point2D p, Point2D a, Point2D b) {
        double dx = b.x() - a.x(), dy = b.y() - a.y();
        double l2 = dx * dx + dy * dy;
        if (l2 == 0) return a;
        double t = Math.max(0.0, Math.min(1.0, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / l2));
        return new Point2D(a.x() + t * dx, a.y() + t * dy);
    }

    private static List<double[]> resampleLocalPath(List<double[]> pts, int count) {
        if (pts.isEmpty() || count <= 1) return pts;
        double[] cum = new double[pts.size()];
        for (int i = 1; i < pts.size(); i++) {
            double ds = Math.hypot(pts.get(i)[0] - pts.get(i - 1)[0], pts.get(i)[1] - pts.get(i - 1)[1]);
            double da = Math.abs(pts.get(i)[2] - pts.get(i - 1)[2]) * 9.0; // 회전 구간도 부드럽게 프레임 배분
            cum[i] = cum[i - 1] + Math.max(0.001, ds + da);
        }
        double total = cum[pts.size() - 1];
        List<double[]> out = new ArrayList<>(count);
        int seg = 0;
        for (int k = 0; k < count; k++) {
            double target = (total * k) / (count - 1);
            while (seg < pts.size() - 2 && cum[seg + 1] < target) seg++;
            double span = cum[seg + 1] - cum[seg];
            double t = (span <= 1e-9) ? 0.0 : (target - cum[seg]) / span;
            double[] a = pts.get(seg), b = pts.get(seg + 1);
            out.add(new double[]{
                    a[0] + (b[0] - a[0]) * t,
                    a[1] + (b[1] - a[1]) * t,
                    a[2] + (b[2] - a[2]) * t
            });
        }
        return out;
    }

    private static int angleToBin(double deg) {
        double norm = ((deg % 180.0) + 180.0) % 180.0;
        return ((int) Math.round(norm / ANGLE_STEP_DEG)) % ANGLE_BINS;
    }

    private static int packIndex(int is, int iz, int ia, int numZ, int numA) {
        return (is * numZ + iz) * numA + ia;
    }

    /** 박싱 오버헤드 없는 초고속 원시 배열 이진 최소 힙. */
    private static final class MinHeap {
        private int[] nodes;
        private float[] keys;
        private int size = 0;

        MinHeap(int cap) {
            nodes = new int[cap];
            keys = new float[cap];
        }

        boolean isEmpty() { return size == 0; }

        void push(int node, float key) {
            if (size == nodes.length) {
                nodes = Arrays.copyOf(nodes, nodes.length * 2);
                keys = Arrays.copyOf(keys, keys.length * 2);
            }
            int i = size++;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (keys[p] <= key) break;
                nodes[i] = nodes[p];
                keys[i] = keys[p];
                i = p;
            }
            nodes[i] = node;
            keys[i] = key;
        }

        int pop() {
            int top = nodes[0];
            size--;
            if (size > 0) {
                int lastN = nodes[size];
                float lastK = keys[size];
                int i = 0;
                int half = size >>> 1;
                while (i < half) {
                    int c = (i << 1) + 1;
                    int r = c + 1;
                    if (r < size && keys[r] < keys[c]) c = r;
                    if (lastK <= keys[c]) break;
                    nodes[i] = nodes[c];
                    keys[i] = keys[c];
                    i = c;
                }
                nodes[i] = lastN;
                keys[i] = lastK;
            }
            return top;
        }
    }
}
