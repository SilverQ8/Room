package com.roomplanner.ui;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Triangulator;
import com.roomplanner.model.Wall;
import com.roomplanner.service.PassageMotionPlanner.ResolvedPosture;
import com.roomplanner.service.PassageMotionPlanner.SimFrame;
import com.roomplanner.service.PassageMotionPlanner.SimulationResult;

import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Point3D;
import javafx.scene.AmbientLight;
import javafx.scene.Group;
import javafx.scene.PerspectiveCamera;
import javafx.scene.PointLight;
import javafx.scene.Scene;
import javafx.scene.SceneAntialiasing;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.Box;
import javafx.scene.shape.CullFace;
import javafx.scene.shape.Cylinder;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.Sphere;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.transform.Rotate;
import javafx.scene.transform.Translate;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 가구 문 통과 시뮬레이션 전용 3D 인터랙티브 뷰어 (JavaFX).
 *
 * - Viewer3D와 동일한 오른손/왼손 좌표 매핑(도면 x -> X, 도면 y -> -Z, 높이 h -> -Y, Y축 회전 +deg)을 사용한다.
 * - 단순 박스가 아닌 실제 3D 가구 메쉬(침대·소파·책상·옷장·의자·거실장)를 운반 자세(rollZ, pitchX)로 정확히 회전시켜 렌더링한다.
 * - 이동 궤적 마커, 충돌 정지 시 실제 물리 접촉점 3D 빨간 구체(Sphere), 벽 반투명 투시(X-Ray) 모드를 지원한다.
 */
public class Passage3DViewer extends JFXPanel {

    /** 가구 앞·뒤에서 잡고 운반하는 작업자 1명의 2D 평면 위치·방향·양손 파지점 정보. */
    public record MoverPose(
            Point2D bodyCenter,
            Point2D faceDir,
            Point2D leftHand,
            Point2D rightHand,
            double gripHalfSpanMm,
            boolean isLead
    ) {}

    private Group world;
    private Group staticGroup;
    private Group trailGroup;
    private Group furnitureActor;
    private Group moversGroup;
    private Group contactMarkersGroup;
    private Group transparentGroup;
    private Box collisionAuraBox;
    private Mover3D leadMover3D;
    private Mover3D rearMover3D;
    private boolean showMovers = true;

    private final Rotate actorYaw = new Rotate(0, Rotate.Y_AXIS);
    private final Rotate actorPitchX = new Rotate(0, Rotate.X_AXIS);
    private final Rotate actorRollZ = new Rotate(0, Rotate.Z_AXIS);

    private PerspectiveCamera camera;
    private PointLight mainLight;
    private PointLight fillLight;
    private Scene scene;

    private final Translate pivot = new Translate();
    private final Rotate camRotY = new Rotate(28, Rotate.Y_AXIS);
    private final Rotate camRotX = new Rotate(-46, Rotate.X_AXIS);
    private final Translate camDist = new Translate(0, 0, -5200);
    private double dist = 5200;
    private double lastMouseX, lastMouseY;

    private boolean xrayWalls = true; // 기본값: 문 뒤쪽 접근 과정까지 막힘 없이 보이도록 반투명 투시 활성화
    private double defaultYawDeg = 28;
    private Point2D currentDoorCenter = new Point2D(0, 0);
    private double currentDoorHeight = 2100;

    private final List<Box> wallBoxes = new ArrayList<>();
    private PhongMaterial solidWallMat;
    private PhongMaterial xrayWallMat;
    private PhongMaterial corridorWallMat;
    private PhongMaterial corridorXrayMat;
    private PhongMaterial doorFrameMat;
    private PhongMaterial groundMat;
    private PhongMaterial glassMat;
    private PhongMaterial contactSphereMat;
    private PhongMaterial collideAuraMat;

    private Plan cachedPlan;
    private Furniture cachedFurniture;
    private Opening cachedDoor;
    private SimulationResult cachedResult;
    private boolean includeOtherFurniture;

    public Passage3DViewer() {
        Platform.setImplicitExit(false);
        Platform.runLater(this::initScene);
    }

    private void initScene() {
        solidWallMat = material(Color.web("#dfdbe0"), 0.15);
        xrayWallMat = translucentMaterial(Color.color(0.75, 0.82, 0.92, 0.30));
        corridorWallMat = material(Color.web("#6e849c"), 0.2);
        corridorXrayMat = translucentMaterial(Color.color(0.42, 0.62, 0.85, 0.34));
        doorFrameMat = material(Color.web("#f0a830"), 0.45);
        groundMat = material(Color.web("#181d25"), 0.08);
        glassMat = translucentMaterial(Color.color(0.60, 0.85, 1.0, 0.30));
        contactSphereMat = material(Color.web("#ff3b30"), 0.7);
        collideAuraMat = translucentMaterial(Color.color(1.0, 0.18, 0.18, 0.30));

        Group root = new Group();
        world = new Group();
        staticGroup = new Group();
        trailGroup = new Group();
        furnitureActor = new Group();
        moversGroup = new Group();
        contactMarkersGroup = new Group();
        transparentGroup = new Group();
        world.getChildren().addAll(staticGroup, trailGroup, furnitureActor, moversGroup, contactMarkersGroup, transparentGroup);

        camera = new PerspectiveCamera(true);
        camera.setNearClip(15);
        camera.setFarClip(400_000);
        camera.setFieldOfView(36);
        camera.getTransforms().addAll(pivot, camRotY, camRotX, camDist);

        AmbientLight ambient = new AmbientLight(Color.gray(0.58));
        mainLight = new PointLight(Color.gray(0.52));
        fillLight = new PointLight(Color.gray(0.28));

        root.getChildren().addAll(world, camera, ambient, mainLight, fillLight);
        scene = new Scene(root, 560, 520, true, SceneAntialiasing.BALANCED);
        scene.setFill(Color.web("#11151c"));
        scene.setCamera(camera);

        scene.setOnMousePressed(e -> {
            lastMouseX = e.getSceneX();
            lastMouseY = e.getSceneY();
        });
        scene.setOnMouseDragged(e -> {
            double dx = e.getSceneX() - lastMouseX;
            double dy = e.getSceneY() - lastMouseY;
            lastMouseX = e.getSceneX();
            lastMouseY = e.getSceneY();
            if (e.isPrimaryButtonDown()) {
                camRotY.setAngle(camRotY.getAngle() + dx * 0.42);
                camRotX.setAngle(Math.max(-89, Math.min(-4, camRotX.getAngle() - dy * 0.32)));
            } else if (e.isSecondaryButtonDown()) {   // 이동 (우클릭 드래그)
                double k = dist / 800.0;
                double yaw = Math.toRadians(camRotY.getAngle());
                pivot.setX(pivot.getX() - dx * k * Math.cos(yaw) + dy * k * Math.sin(yaw));
                pivot.setZ(pivot.getZ() + dx * k * Math.sin(yaw) + dy * k * Math.cos(yaw));
            }
        });
        scene.setOnScroll(e -> {
            dist = Math.max(700, Math.min(45_000, dist * Math.exp(-e.getDeltaY() * 0.002)));
            camDist.setZ(-dist);
        });

        setScene(scene);
    }

    public void setXrayWalls(boolean xray) {
        this.xrayWalls = xray;
        Platform.runLater(() -> {
            if (cachedPlan != null && cachedResult != null) {
                rebuildWorldInternal(false);
            }
        });
    }

    public boolean isXrayWalls() {
        return xrayWalls;
    }

    public void setShowMovers(boolean show) {
        this.showMovers = show;
        Platform.runLater(() -> {
            if (moversGroup != null) {
                moversGroup.setVisible(show);
            }
        });
    }

    public boolean isShowMovers() {
        return showMovers;
    }

    /** 시점 프리셋: 0 = 기본 입체 시점, 1 = 상단 조감도, 2 = 문 정면 눈높이 */
    public void applyCameraPreset(int preset) {
        Platform.runLater(() -> {
            pivot.setX(currentDoorCenter.x());
            pivot.setZ(-currentDoorCenter.y());
            if (preset == 1) {
                pivot.setY(-400);
                camRotY.setAngle(defaultYawDeg);
                camRotX.setAngle(-87);
                dist = 6200;
            } else if (preset == 2) {
                pivot.setY(-currentDoorHeight * 0.48);
                camRotY.setAngle(defaultYawDeg - 18);
                camRotX.setAngle(-16);
                dist = 3900;
            } else {
                pivot.setY(-currentDoorHeight * 0.42);
                camRotY.setAngle(defaultYawDeg);
                camRotX.setAngle(-46);
                dist = 5200;
            }
            camDist.setZ(-dist);
        });
    }

    /** 새로운 시뮬레이션 결과로 3D 월드(벽체, 문틀, 가구 메쉬, 바닥 궤적)를 구축한다. */
    public void loadSimulation(Plan plan, Furniture targetFurniture, Opening targetDoor,
                               SimulationResult result, boolean includeOtherFurn, boolean resetCamera) {
        Platform.runLater(() -> {
            this.cachedPlan = plan;
            this.cachedFurniture = targetFurniture;
            this.cachedDoor = targetDoor;
            this.cachedResult = result;
            this.includeOtherFurniture = includeOtherFurn;
            rebuildWorldInternal(resetCamera);
            if (!result.frames().isEmpty()) {
                updateFrameInternal(result.frames().get(0), result.posture());
            }
        });
    }

    /** 타임라인의 특정 프레임을 즉시 3D 화면에 반영한다. */
    public void updateFrame(SimFrame frame, ResolvedPosture posture) {
        if (frame == null || posture == null) return;
        Platform.runLater(() -> updateFrameInternal(frame, posture));
    }

    /** 테스트 및 검증용 3D 화면 스냅샷 캡처. */
    public BufferedImage snapshot() throws Exception {
        CompletableFuture<BufferedImage> future = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                WritableImage wi = scene.snapshot(null);
                future.complete(SwingFXUtils.fromFXImage(wi, null));
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future.get(15, TimeUnit.SECONDS);
    }

    // ----------------------------------------------------------------------
    // 내부 JavaFX 스레드 렌더링 로직
    // ----------------------------------------------------------------------

    private void rebuildWorldInternal(boolean resetCamera) {
        if (world == null || cachedPlan == null || cachedResult == null || cachedDoor == null) return;

        staticGroup.getChildren().clear();
        trailGroup.getChildren().clear();
        furnitureActor.getChildren().clear();
        moversGroup.getChildren().clear();
        contactMarkersGroup.getChildren().clear();
        transparentGroup.getChildren().clear();
        wallBoxes.clear();

        Point2D doorCenter = cachedResult.doorCenter();
        currentDoorCenter = doorCenter;
        currentDoorHeight = cachedDoor.height();

        // 1. 바깥 바닥 지면
        Box ground = new Box(26_000, 12, 26_000);
        ground.setMaterial(groundMat);
        ground.setTranslateX(doorCenter.x());
        ground.setTranslateY(10);
        ground.setTranslateZ(-doorCenter.y());
        staticGroup.getChildren().add(ground);

        // 2. 방 바닥 메쉬
        for (Room r : cachedPlan.getRooms()) {
            addRoomFloor(r);
        }

        // 3. 다른 배치된 가구들 (불투명/반투명 렌더링)
        if (includeOtherFurniture) {
            for (Furniture other : cachedPlan.getFurniture()) {
                if (other == cachedFurniture) continue;
                staticGroup.getChildren().add(FurnitureModels.build(other, false));
            }
        }

        // 4. 이동 궤적 리본/마커 (바닥 바로 위 Y = -4)
        buildFloorTrail(cachedResult);

        // 5. 대상 가구 3D 액터 (실제 가구 3D 모델 + 운반 자세 회전) 및 앞뒤 운반 작업자
        buildFurnitureActor(cachedFurniture, cachedResult.posture());
        buildMovers3D(cachedResult);

        // 6. 문틀 하이라이트 프레임 (좌/우 기둥 + 상단 인방: 항상 불투명 황금빛으로 명확히 표시)
        addHighlightedDoorFrame(cachedDoor);

        // 7. 벽체 및 반투명 유리창 (투시 모드일 때는 반투명 물체이므로 가구 액터보다 나중에 추가하여 Z-버퍼 투과 보장!)
        List<Box> deferredTransparentBoxes = new ArrayList<>();
        PhongMaterial activeWallMat = xrayWalls ? xrayWallMat : solidWallMat;
        for (Wall w : cachedPlan.getWalls()) {
            List<Opening> ops = (w == cachedDoor.wall()) ? List.of(cachedDoor) : cachedPlan.openingsOf(w);
            addWallPieces(w, ops, activeWallMat, xrayWalls, deferredTransparentBoxes);
        }

        // 선택적 복도 시뮬레이션 벽체
        PhongMaterial activeCorrMat = xrayWalls ? corridorXrayMat : corridorWallMat;
        for (Wall cw : cachedResult.extraCorridorWalls()) {
            addWallPieces(cw, List.of(), activeCorrMat, xrayWalls, deferredTransparentBoxes);
        }

        transparentGroup.getChildren().addAll(deferredTransparentBoxes);

        // 카메라 및 조명 배치
        Point2D inNorm = cachedResult.inwardNormal();
        // 진입 출발측에서 문 안쪽을 비스듬히 내려다보는 직관적 각도 계산
        double normDeg = Math.toDegrees(Math.atan2(inNorm.y(), inNorm.x()));
        defaultYawDeg = normDeg - 62.0;

        if (resetCamera) {
            pivot.setX(doorCenter.x());
            pivot.setY(-currentDoorHeight * 0.42);
            pivot.setZ(-doorCenter.y());
            camRotY.setAngle(defaultYawDeg);
            camRotX.setAngle(-46);
            dist = 5200;
            camDist.setZ(-dist);
        }

        mainLight.setTranslateX(doorCenter.x() - inNorm.x() * 2800 + 1500);
        mainLight.setTranslateY(-5200);
        mainLight.setTranslateZ(-(doorCenter.y() - inNorm.y() * 2800 - 1500));

        fillLight.setTranslateX(doorCenter.x() + inNorm.x() * 2600 - 1200);
        fillLight.setTranslateY(-3800);
        fillLight.setTranslateZ(-(doorCenter.y() + inNorm.y() * 2600));
    }

    private void buildFurnitureActor(Furniture f, ResolvedPosture posture) {
        furnitureActor.getTransforms().clear();
        furnitureActor.getChildren().clear();

        Group centeredMesh = buildCenteredCleanFurnitureMesh(f);

        collisionAuraBox = new Box(f.getWidth() + 26, f.getHeight() + 26, f.getDepth() + 26);
        collisionAuraBox.setMaterial(collideAuraMat);
        collisionAuraBox.setVisible(false);

        furnitureActor.getChildren().addAll(centeredMesh, collisionAuraBox);

        actorRollZ.setAngle(posture.rollZDeg());
        actorPitchX.setAngle(posture.pitchXDeg());
        actorYaw.setAngle(0);

        // 변환 적용 순서 (오른쪽 -> 왼쪽): RollZ/PitchX(운반 자세) -> Yaw(2D 평면 회전) -> Translate(월드 위치 및 바닥 안착)
        furnitureActor.getTransforms().addAll(actorYaw, actorPitchX, actorRollZ);
    }

    private void updateFrameInternal(SimFrame frame, ResolvedPosture posture) {
        if (furnitureActor == null) return;

        furnitureActor.setTranslateX(frame.center().x());
        furnitureActor.setTranslateY(-posture.effH() / 2.0);
        furnitureActor.setTranslateZ(-frame.center().y());

        actorYaw.setAngle(frame.rotationDeg());
        actorPitchX.setAngle(posture.pitchXDeg());
        actorRollZ.setAngle(posture.rollZDeg());

        // 앞뒤 운반 작업자 위치·방향·보행 다리 스윙 갱신
        if (leadMover3D != null && rearMover3D != null && cachedResult != null) {
            List<MoverPose> poses = computeMoverPoses(cachedResult, frame);
            double walkSwingDeg = frame.blockedHere() ? 0.0 : Math.sin(frame.progress() * Math.PI * 10.0) * 20.0;
            for (MoverPose mp : poses) {
                Mover3D actor = mp.isLead() ? leadMover3D : rearMover3D;
                actor.updatePose(mp.bodyCenter(), mp.faceDir(), mp.isLead() ? walkSwingDeg : -walkSwingDeg);
            }
        }

        if (collisionAuraBox != null) {
            collisionAuraBox.setVisible(frame.blockedHere());
        }

        // 물리적 접촉점 3D 구체 렌더링
        contactMarkersGroup.getChildren().clear();
        if (frame.blockedHere()) {
            if (frame.heightBlocked() && cachedDoor != null) {
                // 상단 문틀(Lintel) 충돌 마커
                Point2D dc = cachedResult.doorCenter();
                Sphere s = new Sphere(65);
                s.setMaterial(contactSphereMat);
                s.setTranslateX(dc.x());
                s.setTranslateY(-cachedDoor.height());
                s.setTranslateZ(-dc.y());
                contactMarkersGroup.getChildren().add(s);
            }
            for (Point2D cp : frame.contactPoints()) {
                double markerY = frame.heightBlocked()
                        ? -Math.min(posture.effH(), cachedDoor.height())
                        : -Math.min(posture.effH() * 0.5, 600.0);
                Sphere s = new Sphere(55);
                s.setMaterial(contactSphereMat);
                s.setTranslateX(cp.x());
                s.setTranslateY(markerY);
                s.setTranslateZ(-cp.y());
                contactMarkersGroup.getChildren().add(s);
            }
        }
    }

    /**
     * 원점(0,0,0)을 정중앙으로 하며 정확히 [-W/2..W/2] x [-H/2..H/2] x [-D/2..D/2] 경계 안에 들어오는
     * 실제 3D 가구 모델을 생성한다 (기울여 운반할 때 공중에 뜬 장식용 모니터 등이 경계를 벗어나지 않도록 정밀 모델링).
     */
    private Group buildCenteredCleanFurnitureMesh(Furniture f) {
        Group g = new Group();
        double w = f.getWidth(), d = f.getDepth(), h = f.getHeight();
        PhongMaterial main = material(Color.web(String.format("#%06X", f.getRgb())), 0.25);

        // 바닥 Y = +h/2, 윗면 Y = -h/2 (중심 Y = 0)
        double bottomY = h / 2.0;

        if (f.getCustomShape() != null && !f.getCustomShape().isEmpty()) {
            Group voxelGroup = new Group();
            FurnitureModels.custom(voxelGroup, f.getCustomShape(), w, d, h, main);
            voxelGroup.setTranslateY(bottomY);
            g.getChildren().add(voxelGroup);
            return g;
        }

        switch (f.getType()) {
            case BED -> {
                PhongMaterial wood = material(Color.web("#5C4033"), 0.2);
                PhongMaterial sheet = material(Color.web("#f4f6f9"), 0.15);
                double frameH = Math.min(240, h * 0.36);
                double mattH = Math.min(240, h * 0.36);
                addBox(g, w, frameH, d, 0, bottomY - frameH / 2.0, 0, wood);
                addBox(g, w - 50, mattH, d - 50, 0, bottomY - frameH - mattH / 2.0, 15, main);
                addBox(g, w, h, Math.min(110, d * 0.1), 0, 0, -d / 2.0 + Math.min(55, d * 0.05), wood);
                double pillowY = bottomY - frameH - mattH - 35;
                if (pillowY - 35 >= -h / 2.0) {
                    addBox(g, w * 0.34, 70, d * 0.18, -w * 0.23, pillowY, -d / 2.0 + d * 0.18, sheet);
                    addBox(g, w * 0.34, 70, d * 0.18, +w * 0.23, pillowY, -d / 2.0 + d * 0.18, sheet);
                }
            }
            case SOFA -> {
                PhongMaterial cushion = material(Color.web(String.format("#%06X", f.getRgb())).brighter(), 0.2);
                double seatH = h * 0.44;
                double backD = Math.min(200, d * 0.26);
                double armW = Math.min(150, w * 0.12);
                addBox(g, w, seatH, d, 0, bottomY - seatH / 2.0, 0, main);
                addBox(g, w, h, backD, 0, 0, -d / 2.0 + backD / 2.0, main);
                addBox(g, armW, h * 0.72, d, -w / 2.0 + armW / 2.0, bottomY - h * 0.36, 0, cushion);
                addBox(g, armW, h * 0.72, d, +w / 2.0 - armW / 2.0, bottomY - h * 0.36, 0, cushion);
            }
            case DESK -> {
                PhongMaterial leg = material(Color.web("#2d333b"), 0.3);
                double topH = Math.min(55, h * 0.1);
                double legH = h - topH;
                addBox(g, w, topH, d, 0, -h / 2.0 + topH / 2.0, 0, main);
                double xOff = Math.max(0, w / 2.0 - 40), zOff = Math.max(0, d / 2.0 - 40);
                for (int sx : new int[]{-1, 1}) {
                    for (int sz : new int[]{-1, 1}) {
                        addBox(g, 45, legH, 45, sx * xOff, bottomY - legH / 2.0, sz * zOff, leg);
                    }
                }
            }
            case CHAIR -> {
                PhongMaterial leg = material(Color.web("#262b33"), 0.3);
                double seatH = h * 0.50;
                addBox(g, w, 40, d, 0, bottomY - seatH, 0, main);
                addBox(g, w, h - seatH, 40, 0, -h / 2.0 + (h - seatH) / 2.0, -d / 2.0 + 20, main);
                double xOff = Math.max(0, w / 2.0 - 28), zOff = Math.max(0, d / 2.0 - 28);
                for (int sx : new int[]{-1, 1}) {
                    for (int sz : new int[]{-1, 1}) {
                        addBox(g, 30, seatH, 30, sx * xOff, bottomY - seatH / 2.0, sz * zOff, leg);
                    }
                }
            }
            case WARDROBE -> {
                PhongMaterial handle = material(Color.web("#d0d7de"), 0.6);
                PhongMaterial seam = material(Color.web("#22272e"), 0.1);
                addBox(g, w, h, d, 0, 0, 0, main);
                addBox(g, 8, h * 0.92, 6, 0, 0, d / 2.0 - 2, seam);
                addBox(g, 18, Math.min(220, h * 0.15), 16, 48, 0, d / 2.0 - 6, handle);
                addBox(g, 18, Math.min(220, h * 0.15), 16, -48, 0, d / 2.0 - 6, handle);
            }
            case TV_STAND -> {
                PhongMaterial dark = material(Color.web("#1c2128"), 0.4);
                double cabH = Math.min(420, h * 0.42);
                addBox(g, w, cabH, d, 0, bottomY - cabH / 2.0, 0, main);
                if (h > cabH + 120) {
                    double tvH = h - cabH - 60;
                    addBox(g, 70, 80, 70, 0, bottomY - cabH - 35, 0, dark);
                    addBox(g, w * 0.76, tvH, Math.min(45, d * 0.2), 0, -h / 2.0 + tvH / 2.0, 0, dark);
                }
            }
            case CUSTOM -> addBox(g, w, h, d, 0, 0, 0, main);
        }
        return g;
    }

    private void buildFloorTrail(SimulationResult res) {
        PhongMaterial trailMat = material(res.passed() ? Color.web("#3fb950") : Color.web("#f85149"), 0.3);
        List<SimFrame> frames = res.frames();
        for (int i = 0; i < frames.size(); i += 4) {
            Point2D p = frames.get(i).center();
            Cylinder dot = new Cylinder(22, 6);
            dot.setMaterial(trailMat);
            dot.setTranslateX(p.x());
            dot.setTranslateY(-3);
            dot.setTranslateZ(-p.y());
            trailGroup.getChildren().add(dot);
        }
    }

    private void addHighlightedDoorFrame(Opening door) {
        Wall w = door.wall();
        double t = w.thickness() * 1.16;
        double dh = door.height();
        double deg = Math.toDegrees(w.angle());
        double ux = (w.end().x() - w.start().x()) / w.length();
        double uy = (w.end().y() - w.start().y()) / w.length();

        double jambThick = 32.0;
        Box leftJamb = createWallAlignedBox(w, ux, uy, deg, door.offset() - jambThick, door.offset(), 0, dh, t, doorFrameMat);
        Box rightJamb = createWallAlignedBox(w, ux, uy, deg, door.endOffset(), door.endOffset() + jambThick, 0, dh, t, doorFrameMat);
        Box topHeader = createWallAlignedBox(w, ux, uy, deg, door.offset() - jambThick, door.endOffset() + jambThick,
                dh, Math.min(w.height(), dh + 42.0), t, doorFrameMat);

        if (leftJamb != null) staticGroup.getChildren().add(leftJamb);
        if (rightJamb != null) staticGroup.getChildren().add(rightJamb);
        if (topHeader != null) staticGroup.getChildren().add(topHeader);
    }

    private void addWallPieces(Wall w, List<Opening> openings, PhongMaterial mat,
                               boolean transparentMode, List<Box> deferredTransparent) {
        double len = w.length();
        if (len < 1) return;
        double h = w.height(), t = w.thickness();
        double ux = (w.end().x() - w.start().x()) / len;
        double uy = (w.end().y() - w.start().y()) / len;
        double deg = Math.toDegrees(w.angle());

        List<double[]> pieces = new ArrayList<>();
        double cur = 0;
        for (Opening o : openings) {
            double a = Math.max(o.offset(), cur), b = Math.min(o.endOffset(), len);
            if (b <= a) continue;
            if (a > cur) pieces.add(new double[]{cur, a, 0, h});
            double top = Math.min(h, o.sill() + o.height());
            if (o.sill() > 0) pieces.add(new double[]{a, b, 0, Math.min(o.sill(), h)});
            if (top < h) pieces.add(new double[]{a, b, top, h});
            if (o.type() == Opening.Type.WINDOW && top > o.sill()) {
                Box glass = createWallAlignedBox(w, ux, uy, deg, a, b, o.sill(), top, t * 0.15, glassMat);
                if (glass != null) deferredTransparent.add(glass);
            }
            cur = b;
        }
        if (cur < len) pieces.add(new double[]{cur, len, 0, h});

        for (double[] p : pieces) {
            double a = p[0] - (p[0] <= 1e-6 ? t / 2.0 : 0);
            double b = p[1] + (p[1] >= len - 1e-6 ? t / 2.0 : 0);
            Box box = createWallAlignedBox(w, ux, uy, deg, a, b, p[2], p[3], t, mat);
            if (box != null) {
                wallBoxes.add(box);
                if (transparentMode) {
                    deferredTransparent.add(box);
                } else {
                    staticGroup.getChildren().add(box);
                }
            }
        }
    }

    private Box createWallAlignedBox(Wall w, double ux, double uy, double deg,
                                     double a, double b, double y0, double y1, double depth, PhongMaterial mat) {
        double length = b - a, height = y1 - y0;
        if (length <= 0 || height <= 0) return null;
        double mid = (a + b) / 2.0;
        Box box = new Box(length, height, depth);
        box.setMaterial(mat);
        box.setTranslateX(w.start().x() + ux * mid);
        box.setTranslateY(-(y0 + y1) / 2.0);
        box.setTranslateZ(-(w.start().y() + uy * mid));
        box.setRotationAxis(Rotate.Y_AXIS);
        box.setRotate(deg); // Viewer3D와 100% 일치하는 양수(+) 각도 회전
        return box;
    }

    private void addRoomFloor(Room r) {
        List<Point2D> c = r.getCorners();
        List<int[]> tris = Triangulator.triangulate(c);
        if (tris.isEmpty()) return;

        TriangleMesh mesh = new TriangleMesh();
        for (Point2D p : c) {
            mesh.getPoints().addAll((float) p.x(), 0f, (float) -p.y());
        }
        mesh.getTexCoords().addAll(0f, 0f);
        for (int[] t : tris) {
            mesh.getFaces().addAll(t[0], 0, t[2], 0, t[1], 0);
        }
        MeshView view = new MeshView(mesh);
        view.setCullFace(CullFace.NONE);
        Color base = Color.web(String.format("#%06X", r.getFillRgb())).deriveColor(0, 0.55, 0.36, 1.0);
        view.setMaterial(material(base, 0.1));
        staticGroup.getChildren().add(view);
    }

    private static void addBox(Group g, double w, double h, double d, double x, double y, double z, PhongMaterial m) {
        if (w <= 0 || h <= 0 || d <= 0) return;
        Box b = new Box(w, h, d);
        b.setTranslateX(x);
        b.setTranslateY(y);
        b.setTranslateZ(z);
        b.setMaterial(m);
        g.getChildren().add(b);
    }

    /**
     * 시뮬레이션 현재 프레임에서 가구의 진행 방향 앞·뒤 양 끝을 잡고 있는 2인 운반 작업자 좌표를 계산한다.
     * (2D 캔버스와 3D 뷰어가 완전히 동일한 물리 좌표를 공유하도록 static 제공)
     */
    public static List<MoverPose> computeMoverPoses(SimulationResult result, SimFrame frame) {
        if (result == null || frame == null || frame.corners().size() < 4 || result.frames().isEmpty()) {
            return List.of();
        }
        ResolvedPosture posture = result.posture();
        double effW = posture.effW();
        double effD = posture.effD();

        SimFrame f0 = result.frames().get(0);
        SimFrame fLast = result.frames().get(result.frames().size() - 1);
        double tx = fLast.center().x() - f0.center().x();
        double ty = fLast.center().y() - f0.center().y();
        if (Math.hypot(tx, ty) < 10.0) {
            tx = result.inwardNormal().x();
            ty = result.inwardNormal().y();
        }

        // 긴 수평 축 양 끝을 잡는 것을 기본으로 하되, 정사각형에 가까우면 초기 진행 방향과 나란한 축을 선택
        boolean holdAlongW;
        if (Math.abs(effW - effD) > 40.0) {
            holdAlongW = effW >= effD;
        } else {
            List<Point2D> c0 = f0.corners();
            Point2D wMid0 = mid(c0.get(1), c0.get(2));
            Point2D dMid0 = mid(c0.get(2), c0.get(3));
            double dotW = Math.abs((wMid0.x() - f0.center().x()) * tx + (wMid0.y() - f0.center().y()) * ty);
            double dotD = Math.abs((dMid0.x() - f0.center().x()) * tx + (dMid0.y() - f0.center().y()) * ty);
            holdAlongW = dotW >= dotD;
        }

        // 0번 프레임 기준으로 어느 쪽 끝이 선두(앞사람)인지 고정 (회전 중 앞·뒤 사람이 뒤바뀌지 않도록)
        List<Point2D> c0 = f0.corners();
        Point2D endA0 = holdAlongW ? mid(c0.get(1), c0.get(2)) : mid(c0.get(2), c0.get(3));
        boolean aIsLead = ((endA0.x() - f0.center().x()) * tx + (endA0.y() - f0.center().y()) * ty) >= 0.0;

        List<Point2D> c = frame.corners();
        Point2D endA = holdAlongW ? mid(c.get(1), c.get(2)) : mid(c.get(2), c.get(3));
        Point2D endB = holdAlongW ? mid(c.get(3), c.get(0)) : mid(c.get(0), c.get(1));
        double edgeSpan = holdAlongW ? effD : effW;
        double halfGrip = Math.min(185.0, Math.max(85.0, edgeSpan * 0.34));

        MoverPose poseA = buildSingleMoverPose(frame.center(), endA, halfGrip, aIsLead);
        MoverPose poseB = buildSingleMoverPose(frame.center(), endB, halfGrip, !aIsLead);
        return aIsLead ? List.of(poseA, poseB) : List.of(poseB, poseA);
    }

    private static MoverPose buildSingleMoverPose(Point2D furnCenter, Point2D edgeMid, double halfGrip, boolean isLead) {
        double ox = edgeMid.x() - furnCenter.x();
        double oy = edgeMid.y() - furnCenter.y();
        double len = Math.max(1e-6, Math.hypot(ox, oy));
        ox /= len;
        oy /= len;

        double standGap = 275.0; // 가구 끝면에서 사람 몸통 중심까지 거리(mm)
        Point2D body = new Point2D(edgeMid.x() + ox * standGap, edgeMid.y() + oy * standGap);
        Point2D faceDir = new Point2D(-ox, -oy); // 항상 가구 쪽을 바라보며 파지
        // 사람 기준 좌/우 수직 벡터
        double rx = -faceDir.y();
        double ry = faceDir.x();
        Point2D leftHand = new Point2D(edgeMid.x() - rx * halfGrip, edgeMid.y() - ry * halfGrip);
        Point2D rightHand = new Point2D(edgeMid.x() + rx * halfGrip, edgeMid.y() + ry * halfGrip);
        return new MoverPose(body, faceDir, leftHand, rightHand, halfGrip, isLead);
    }

    private static Point2D mid(Point2D a, Point2D b) {
        return new Point2D((a.x() + b.x()) * 0.5, (a.y() + b.y()) * 0.5);
    }

    private void buildMovers3D(SimulationResult result) {
        moversGroup.getChildren().clear();
        moversGroup.setVisible(showMovers);
        if (result.frames().isEmpty()) return;

        List<MoverPose> initPoses = computeMoverPoses(result, result.frames().get(0));
        double halfGrip = initPoses.isEmpty() ? 140.0 : initPoses.get(0).gripHalfSpanMm();
        double effH = result.posture().effH();
        double gripH = Math.max(660.0, Math.min(1150.0, Math.min(effH - 50.0, Math.max(740.0, effH * 0.68))));

        // 선두 작업자(파란 작업복 + 노란 안전모), 후미 작업자(초록 작업복 + 하늘색 안전모)
        leadMover3D = new Mover3D(Color.web("#2f81f7"), Color.web("#f0b429"), gripH, halfGrip);
        rearMover3D = new Mover3D(Color.web("#2ea043"), Color.web("#58a6ff"), gripH, halfGrip);
        moversGroup.getChildren().addAll(leadMover3D.root, rearMover3D.root);
    }

    /**
     * 가구를 양손으로 잡고 옮기는 3D 운반 작업자 모델 (로컬 +X 방향이 정면/가구 방향, 바닥 Y=0, 위쪽 -Y).
     */
    private static final class Mover3D {
        final Group root = new Group();
        private final Rotate yawRot = new Rotate(0, Rotate.Y_AXIS);
        private final Rotate leftLegRot = new Rotate(0, Rotate.Z_AXIS);
        private final Rotate rightLegRot = new Rotate(0, Rotate.Z_AXIS);

        Mover3D(Color shirtColor, Color helmetColor, double gripHeightMm, double halfGripSpanMm) {
            PhongMaterial skinMat = material(Color.web("#f2c5a0"), 0.18);
            PhongMaterial shirtMat = material(shirtColor, 0.25);
            PhongMaterial pantsMat = material(Color.web("#263040"), 0.15);
            PhongMaterial shoeMat = material(Color.web("#161b22"), 0.3);
            PhongMaterial helmetMat = material(helmetColor, 0.45);

            root.getTransforms().add(yawRot);

            // 1. 머리 & 안전모 (바라보는 +X 쪽으로 챙이 나와 방향 식별이 명확함)
            Sphere head = new Sphere(100);
            head.setMaterial(skinMat);
            head.setTranslateY(-1575);

            Sphere helmetDome = new Sphere(108);
            helmetDome.setMaterial(helmetMat);
            helmetDome.setScaleY(0.68);
            helmetDome.setTranslateY(-1618);

            Box helmetVisor = new Box(145, 22, 175);
            helmetVisor.setMaterial(helmetMat);
            helmetVisor.setTranslateX(52);
            helmetVisor.setTranslateY(-1590);

            Cylinder neck = new Cylinder(38, 70);
            neck.setMaterial(skinMat);
            neck.setTranslateY(-1460);

            // 2. 상체 (가구를 들어 올리는 자세로 살짝 앞쪽 +4° 숙임)
            Group torso = new Group();
            addBox(torso, 200, 480, 350, 0, -1195, 0, shirtMat);
            torso.getTransforms().add(new Rotate(-4, 0, -955, 0, Rotate.Z_AXIS));

            // 골반
            addBox(root, 190, 130, 325, 0, -900, 0, pantsMat);

            // 3. 좌/우 다리 (고관절 Y = -835 기준 보행 스윙)
            Group leftLeg = buildLeg(pantsMat, shoeMat);
            leftLeg.setTranslateY(-835);
            leftLeg.setTranslateZ(-92);
            leftLeg.getTransforms().add(leftLegRot);

            Group rightLeg = buildLeg(pantsMat, shoeMat);
            rightLeg.setTranslateY(-835);
            rightLeg.setTranslateZ(+92);
            rightLeg.getTransforms().add(rightLegRot);

            // 4. 좌/우 팔 (어깨에서 팔꿈치를 거쳐 가구 끝면 파지 위치까지 연결)
            Group arms = new Group();
            for (int side : new int[]{-1, 1}) {
                Point3D shoulder = new Point3D(18, -1385, side * 200);
                Point3D hand = new Point3D(258, -gripHeightMm, side * halfGripSpanMm);
                Point3D elbow = new Point3D(
                        118,
                        (-1385 - gripHeightMm) * 0.5 + 85,
                        side * (200 * 0.62 + halfGripSpanMm * 0.38 + 26)
                );

                arms.getChildren().add(buildLimbCylinder(shoulder, elbow, 42, shirtMat));
                Sphere elbowJoint = new Sphere(39);
                elbowJoint.setMaterial(shirtMat);
                elbowJoint.setTranslateX(elbow.getX());
                elbowJoint.setTranslateY(elbow.getY());
                elbowJoint.setTranslateZ(elbow.getZ());
                arms.getChildren().add(elbowJoint);

                arms.getChildren().add(buildLimbCylinder(elbow, hand, 35, skinMat));
                Sphere handSphere = new Sphere(42);
                handSphere.setMaterial(skinMat);
                handSphere.setTranslateX(hand.getX());
                handSphere.setTranslateY(hand.getY());
                handSphere.setTranslateZ(hand.getZ());
                arms.getChildren().add(handSphere);
            }

            root.getChildren().addAll(head, helmetDome, helmetVisor, neck, torso, leftLeg, rightLeg, arms);
        }

        private static Group buildLeg(PhongMaterial pantsMat, PhongMaterial shoeMat) {
            Group leg = new Group();
            Cylinder shaft = new Cylinder(58, 770);
            shaft.setMaterial(pantsMat);
            shaft.setTranslateY(385);

            Box shoe = new Box(210, 72, 116);
            shoe.setMaterial(shoeMat);
            shoe.setTranslateX(38);
            shoe.setTranslateY(799);

            leg.getChildren().addAll(shaft, shoe);
            return leg;
        }

        private static Cylinder buildLimbCylinder(Point3D a, Point3D b, double radius, PhongMaterial mat) {
            Point3D diff = b.subtract(a);
            double len = Math.max(1.0, diff.magnitude());
            Cylinder cyl = new Cylinder(radius, len);
            cyl.setMaterial(mat);
            Point3D midPt = a.midpoint(b);
            cyl.setTranslateX(midPt.getX());
            cyl.setTranslateY(midPt.getY());
            cyl.setTranslateZ(midPt.getZ());

            // 기본 Cylinder 축 (0, 1, 0)을 diff/len 방향으로 회전: 외적 (0,1,0) x (vx,vy,vz) = (vz, 0, -vx)
            double vx = diff.getX() / len;
            double vy = Math.max(-1.0, Math.min(1.0, diff.getY() / len));
            double vz = diff.getZ() / len;
            Point3D axis = new Point3D(vz, 0, -vx);
            if (axis.magnitude() > 1e-5) {
                cyl.setRotationAxis(axis);
                cyl.setRotate(Math.toDegrees(Math.acos(vy)));
            }
            return cyl;
        }

        void updatePose(Point2D worldPos, Point2D faceDir, double legSwingDeg) {
            root.setTranslateX(worldPos.x());
            root.setTranslateY(0);
            root.setTranslateZ(-worldPos.y());
            // JavaFX (X = x, Z = -y)에서 로컬 +X가 (faceDir.x, -faceDir.y)를 향하도록 Y축 회전
            yawRot.setAngle(Math.toDegrees(Math.atan2(faceDir.y(), faceDir.x())));
            leftLegRot.setAngle(legSwingDeg);
            rightLegRot.setAngle(-legSwingDeg);
        }
    }

    private static PhongMaterial material(Color c, double spec) {
        PhongMaterial m = new PhongMaterial(c);
        m.setSpecularColor(Color.gray(spec));
        return m;
    }

    private static PhongMaterial translucentMaterial(Color c) {
        PhongMaterial m = new PhongMaterial(c);
        m.setSpecularColor(Color.gray(0.4));
        m.setSpecularPower(28.0);
        return m;
    }
}
