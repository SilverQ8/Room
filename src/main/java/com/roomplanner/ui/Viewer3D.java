package com.roomplanner.ui;

import com.roomplanner.model.Furniture;
import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.PlanIO;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Triangulator;
import com.roomplanner.model.Wall;

import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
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
import javafx.scene.shape.MeshView;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.transform.Rotate;
import javafx.scene.transform.Translate;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 2D 도면(Plan)을 3D로 세워서 보여 주는 JavaFX 뷰어 (Swing 안에 JFXPanel로 포함).
 *
 * 좌표 대응 (JavaFX는 Y가 아래쪽이 +):
 *   도면 x  → 3D X,   도면 y → 3D -Z,   높이 → 3D -Y
 * 도면 y를 -Z로 두면 위에서 내려다본 모습이 2D 도면과 같은 방향(거울상 아님)이 된다.
 */
public class Viewer3D extends JFXPanel {

    private Group world;
    private PerspectiveCamera camera;
    private PointLight light;
    private final Translate pivot = new Translate();
    private final Rotate rotY = new Rotate(20, Rotate.Y_AXIS);
    private final Rotate rotX = new Rotate(-55, Rotate.X_AXIS);   // 앞쪽 벽에 가구가 가려지지 않도록 꽤 높은 시점
    private final Translate camDist = new Translate(0, 0, -9000);
    private Scene scene;
    private double dist = 9000;
    private double lastX, lastY;

    private final PhongMaterial wallMat = material(Color.web("#ece8e0"));
    private final PhongMaterial glassMat = createGlassMaterial();
    private final PhongMaterial groundMat = material(Color.web("#9fabb6"));
    private final PhongMaterial fadedWallMat = new PhongMaterial(Color.color(0.93, 0.91, 0.88, 0.13));

    /** 벽 조각 하나와, 그 벽이 바깥쪽을 향하는 방향(도면 좌표의 단위 벡터). */
    private record WallBox(Box box, double nx, double ny) {}
    private final List<WallBox> wallBoxes = new ArrayList<>();
    private double planCx, planCy;
    private boolean fadeFacingWalls = true;

    private static PhongMaterial createGlassMaterial() {
        PhongMaterial m = new PhongMaterial(Color.color(0.65, 0.85, 1.0, 0.38));
        m.setSpecularColor(Color.color(0.8, 0.8, 0.8));
        m.setSpecularPower(32.0);
        return m;
    }

    public Viewer3D() {
        Platform.setImplicitExit(false);
        Platform.runLater(this::initScene);
    }

    // ------------------------------------------------------------------
    // 공개 API
    // ------------------------------------------------------------------

    /** 현재 도면으로 3D 장면을 다시 만든다. (Swing 스레드에서 호출해도 안전) */
    public void rebuild(Plan plan) {
        String snapshot = PlanIO.toText(plan);   // 스레드 간 안전하게 넘기려고 텍스트 복사본 사용
        Platform.runLater(() -> build(PlanIO.fromText(snapshot)));
    }

    /** 카메라가 보고 있는 쪽의 벽(시선을 가리는 벽)을 투명하게 할지 정한다. */
    public void setFadeFacingWalls(boolean on) {
        Platform.runLater(() -> { fadeFacingWalls = on; updateWallFade(); });
    }

    /** 현재 3D 화면을 이미지로 캡처. */
    public BufferedImage snapshot() throws Exception {
        CompletableFuture<BufferedImage> f = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                WritableImage img = scene.snapshot(null);
                f.complete(SwingFXUtils.fromFXImage(img, null));
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f.get(15, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------
    // 장면 초기화 (JavaFX 스레드)
    // ------------------------------------------------------------------

    private void initScene() {
        Group root = new Group();
        world = new Group();

        camera = new PerspectiveCamera(true);
        camera.setNearClip(10);
        camera.setFarClip(500_000);
        camera.setFieldOfView(35);
        // 변환 순서: 카메라를 뒤로 빼고(camDist) → 아래로 기울이고(rotX) → 회전(rotY) → 도면 중심으로 이동(pivot)
        camera.getTransforms().addAll(pivot, rotY, rotX, camDist);
        rotY.angleProperty().addListener((o, a, b) -> updateWallFade());

        AmbientLight ambient = new AmbientLight(Color.gray(0.5));
        light = new PointLight(Color.gray(0.42));

        root.getChildren().addAll(world, camera, ambient, light);
        scene = new Scene(root, 900, 600, true, SceneAntialiasing.BALANCED);
        scene.setFill(Color.web("#e9eef4"));
        scene.setCamera(camera);

        scene.setOnMousePressed(e -> { lastX = e.getSceneX(); lastY = e.getSceneY(); });
        scene.setOnMouseDragged(e -> {
            double dx = e.getSceneX() - lastX, dy = e.getSceneY() - lastY;
            lastX = e.getSceneX();
            lastY = e.getSceneY();
            if (e.isPrimaryButtonDown()) {                       // 회전
                rotY.setAngle(rotY.getAngle() + dx * 0.4);
                rotX.setAngle(Math.max(-89, Math.min(-2, rotX.getAngle() - dy * 0.3)));
            } else if (e.isSecondaryButtonDown() || e.isMiddleButtonDown()) {   // 이동
                double k = dist / 800, yaw = Math.toRadians(rotY.getAngle());
                pivot.setX(pivot.getX() - dx * k * Math.cos(yaw) + dy * k * Math.sin(yaw));
                pivot.setZ(pivot.getZ() + dx * k * Math.sin(yaw) + dy * k * Math.cos(yaw));
            }
        });
        scene.setOnScroll(e -> {                                  // 확대/축소
            dist = Math.max(500, Math.min(400_000, dist * Math.exp(-e.getDeltaY() * 0.002)));
            camDist.setZ(-dist);
        });
        setScene(scene);
    }

    // ------------------------------------------------------------------
    // 도면 → 3D 변환 (JavaFX 스레드)
    // ------------------------------------------------------------------

    private void build(Plan plan) {
        if (world == null) return;
        world.getChildren().clear();

        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (Wall w : plan.getWalls()) {
            for (Point2D p : new Point2D[]{w.start(), w.end()}) {
                minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
                minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
            }
        }
        if (minX > maxX) { minX = 0; maxX = 5000; minY = 0; maxY = 4000; }

        // 1. 방 바닥 (Floor)
        for (Room r : plan.getRooms()) addFloor(r);

        // 2. 가구 (Furniture) - 불투명이므로 유리창보다 먼저 렌더링되어야 창문 뒤로 투과됨
        Set<Furniture> colliding = plan.collidingFurniture();
        for (Furniture f : plan.getFurniture()) {
            world.getChildren().add(FurnitureModels.build(f, colliding.contains(f)));
        }

        double cx = (minX + maxX) / 2, cy = (minY + maxY) / 2;
        double extent = Math.max(Math.max(maxX - minX, maxY - minY), 3000);

        // 4. 바깥 지면 (Ground)
        Box ground = new Box(extent * 14, 10, extent * 14);   // 충분히 크게: 화면 가장자리가 보이지 않도록
        ground.setMaterial(groundMat);
        ground.setTranslateX(cx);
        ground.setTranslateY(12);
        ground.setTranslateZ(-cy);
        world.getChildren().add(ground);

        // 3. 벽체 (Walls) & 창문 유리(Glasses) 분리 수집
        planCx = cx;
        planCy = cy;
        wallBoxes.clear();
        List<Box> windowGlasses = new ArrayList<>();
        for (Wall w : plan.getWalls()) addWall(w, plan.openingsOf(w), windowGlasses);

        // 5. [중요] 반투명 창문 유리는 깊이 버퍼(Z-Buffer) 가림 현상 방지를 위해 모든 불투명 물체 뒤에 마지막으로 추가
        world.getChildren().addAll(windowGlasses);

        pivot.setX(cx);
        pivot.setY(-800);
        pivot.setZ(-cy);
        dist = extent * 1.5 + 2000;
        camDist.setZ(-dist);
        light.setTranslateX(cx - extent * 0.3);
        light.setTranslateY(-extent * 2 - 4000);
        light.setTranslateZ(-cy - extent * 0.8);
        updateWallFade();
    }

    /**
     * 카메라 쪽을 향한 바깥벽을 반투명으로, 나머지는 원래대로 칠한다.
     * 카메라의 수평 방향(도면 좌표)은 회전 각 a에 대해 (-sin a, cos a).
     */
    private void updateWallFade() {
        double a = Math.toRadians(rotY.getAngle());
        double dx = -Math.sin(a), dy = Math.cos(a);
        for (WallBox wb : wallBoxes) {
            boolean facing = fadeFacingWalls && wb.nx() * dx + wb.ny() * dy > 0.15;
            wb.box().setVisible(!facing);   // 보는 쪽 벽은 완전히 숨긴다
        }
    }

    /** 벽 하나를 상자(Box) 조각들로 세운다. 문/창문 부분은 비워 둔다. */
    private void addWall(Wall w, List<Opening> openings, List<Box> windowGlasses) {
        double len = w.length();
        if (len < 1) return;
        double h = w.height(), t = w.thickness();
        double ux = (w.end().x() - w.start().x()) / len, uy = (w.end().y() - w.start().y()) / len;
        double deg = Math.toDegrees(w.angle());
        // 도면 중심에서 멀어지는 쪽의 법선 = 이 벽의 "바깥쪽"
        double onx = -uy, ony = ux;
        double mx = w.start().x() + ux * len / 2 - planCx, my = w.start().y() + uy * len / 2 - planCy;
        if (mx * onx + my * ony < 0) { onx = -onx; ony = -ony; }

        // 조각 = {벽 따라 시작, 끝, 바닥 높이, 윗 높이}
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
                // 유리창은 따로 모아 모든 불투명 물체 렌더링 후 추가
                Box glass = createBox(w, ux, uy, deg, a, b, o.sill(), top, t * 0.15, glassMat);
                if (glass != null) {
                    windowGlasses.add(glass);
                    wallBoxes.add(new WallBox(glass, onx, ony));   // 보는 쪽 벽의 창문 유리도 같이 숨긴다
                }
            }
            cur = b;
        }
        if (cur < len) pieces.add(new double[]{cur, len, 0, h});

        for (double[] p : pieces) {
            // 벽 양 끝은 두께의 절반만큼 늘려서 모서리가 빈틈없이 만나게 한다 (2D의 CAP_SQUARE와 같은 규칙)
            double a = p[0] - (p[0] <= 1e-6 ? t / 2 : 0);
            double b = p[1] + (p[1] >= len - 1e-6 ? t / 2 : 0);
            Box wallPiece = createBox(w, ux, uy, deg, a, b, p[2], p[3], t, wallMat);
            if (wallPiece != null) {
                world.getChildren().add(wallPiece);
                wallBoxes.add(new WallBox(wallPiece, onx, ony));
            }
        }
    }

    private Box createBox(Wall w, double ux, double uy, double deg,
                          double a, double b, double y0, double y1, double depth, PhongMaterial mat) {
        double length = b - a, height = y1 - y0;
        if (length <= 0 || height <= 0) return null;
        double mid = (a + b) / 2;
        Box box = new Box(length, height, depth);
        box.setMaterial(mat);
        box.setTranslateX(w.start().x() + ux * mid);
        box.setTranslateY(-(y0 + y1) / 2);
        box.setTranslateZ(-(w.start().y() + uy * mid));
        box.setRotationAxis(Rotate.Y_AXIS);
        box.setRotate(deg);
        return box;
    }

    /** 방 바닥: 다각형을 삼각형으로 쪼개 TriangleMesh로 만든다. */
    private void addFloor(Room r) {
        List<Point2D> c = r.getCorners();
        List<int[]> tris = Triangulator.triangulate(c);
        if (tris.isEmpty()) return;

        TriangleMesh mesh = new TriangleMesh();
        for (Point2D p : c) {
            mesh.getPoints().addAll((float) p.x(), 0f, (float) -p.y());
        }
        mesh.getTexCoords().addAll(0f, 0f);
        for (int[] t : tris) {
            // 삼각분할 결과는 도면 기준 반시계 방향이다. 3D로 옮기면 y가 -Z가 되어 면의 방향(법선)이
            // 아래쪽을 향하므로, 순서를 뒤집어 위쪽(-Y)을 향하게 해야 조명을 받는다.
            mesh.getFaces().addAll(t[0], 0, t[2], 0, t[1], 0);
        }
        MeshView view = new MeshView(mesh);
        view.setCullFace(CullFace.NONE);   // 위/아래 어느 쪽에서 봐도 보이게
        view.setMaterial(material(Color.web(String.format("#%06X", r.getFillRgb()))));
        world.getChildren().add(view);
    }

    private static PhongMaterial material(Color c) {
        PhongMaterial m = new PhongMaterial(c);
        m.setSpecularColor(Color.gray(0.15));
        return m;
    }
}
