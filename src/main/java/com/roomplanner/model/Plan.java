package com.roomplanner.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** 도면 전체: 벽, 방, 문/창문, 가구의 보관함. 2D 화면과 3D 화면이 모두 이 객체를 바라본다. */
public class Plan {
    private final List<Wall> walls = new ArrayList<>();
    private final List<Room> rooms = new ArrayList<>();
    private final List<Opening> openings = new ArrayList<>();
    private final List<Furniture> furniture = new ArrayList<>();

    public void addWall(Wall w) { walls.add(w); }
    public void addRoom(Room r) { rooms.add(r); }
    public void addOpening(Opening o) { openings.add(o); }
    public void addFurniture(Furniture f) { furniture.add(f); }

    public List<Wall> getWalls() { return List.copyOf(walls); }
    public List<Room> getRooms() { return List.copyOf(rooms); }
    public List<Opening> getOpenings() { return List.copyOf(openings); }
    public List<Furniture> getFurniture() { return List.copyOf(furniture); }

    /** 특정 벽에 속한 개구부를 시작 위치 순으로. */
    public List<Opening> openingsOf(Wall w) {
        List<Opening> list = new ArrayList<>();
        for (Opening o : openings) {
            if (o.wall() == w) list.add(o);
        }
        list.sort(Comparator.comparingDouble(Opening::offset));
        return list;
    }

    // 같은 좌표의 벽이 두 개 있어도 정확히 그 객체만 지우도록 == (동일성)으로 비교한다.
    public void removeWall(Wall w) {
        walls.removeIf(x -> x == w);
        openings.removeIf(o -> o.wall() == w);
    }

    /** 기존 벽을 새 벽(치수/좌표 변경)으로 교체한다. 연결된 개구부도 함께 갱신. */
    public void replaceWall(Wall oldWall, Wall newWall) {
        int idx = -1;
        for (int i = 0; i < walls.size(); i++) {
            if (walls.get(i) == oldWall) { idx = i; break; }
        }
        if (idx >= 0) {
            walls.set(idx, newWall);
            double newLen = newWall.length();
            for (int i = 0; i < openings.size(); i++) {
                Opening o = openings.get(i);
                if (o.wall() == oldWall) {
                    double offset = Math.min(o.offset(), Math.max(0, newLen - o.width()));
                    openings.set(i, new Opening(o.type(), newWall, offset, o.width(), o.sill(), o.height()));
                }
            }
        }
    }

    public void removeRoom(Room r) { rooms.removeIf(x -> x == r); }
    public void removeOpening(Opening o) { openings.removeIf(x -> x == o); }
    public void removeFurniture(Furniture f) { furniture.removeIf(x -> x == f); }

    /**
     * 도면 전체를 pivot 기준으로 균일하게 k배 한다 (가로·세로 같은 비율이라 모양은 그대로).
     * <ul>
     *   <li>k배가 되는 것: 벽의 좌표(= 길이), 방의 꼭짓점(= 면적은 k²배), 가구의 놓인 위치,
     *       문/창이 벽 위에서 놓인 위치(벽 길이에 대한 중심 비율 유지)</li>
     *   <li>그대로인 것: 벽 두께·높이, 문/창의 폭·높이, 가구 자체의 크기·방향 (실제 물건 크기이므로)</li>
     * </ul>
     * 벽과 방은 불변 객체(record)라 새로 만들어 교체하므로, 이 호출 뒤에는 이전에 들고 있던 Wall/Room/Opening
     * 참조가 도면 안에 없다 (선택 상태를 비워야 한다).
     */
    public void scaleLayout(Point2D pivot, double k) {
        if (!(k > 0) || Double.isInfinite(k)) {
            throw new IllegalArgumentException("배율은 0보다 큰 유한한 수여야 합니다: " + k);
        }
        IdentityHashMap<Wall, Wall> renamed = new IdentityHashMap<>();
        for (int i = 0; i < walls.size(); i++) {
            Wall w = walls.get(i);
            Wall nw = new Wall(scaledPoint(w.start(), pivot, k), scaledPoint(w.end(), pivot, k), w.thickness(), w.height());
            renamed.put(w, nw);
            walls.set(i, nw);
        }
        for (int i = 0; i < openings.size(); i++) {
            Opening o = openings.get(i);
            Wall nw = renamed.get(o.wall());
            if (nw == null) continue;
            double center = (o.offset() + o.width() / 2) * k;               // 벽을 따라 잰 중심 위치도 k배
            double offset = Math.max(0, Math.min(nw.length() - o.width(), center - o.width() / 2));
            openings.set(i, new Opening(o.type(), nw, offset, o.width(), o.sill(), o.height()));
        }
        for (int i = 0; i < rooms.size(); i++) {
            Room r = rooms.get(i);
            List<Point2D> moved = new ArrayList<>();
            for (Point2D c : r.getCorners()) moved.add(scaledPoint(c, pivot, k));
            rooms.set(i, new Room(r.getName(), r.getFillRgb(), moved));
        }
        for (Furniture f : furniture) {
            Point2D p = scaledPoint(new Point2D(f.getX(), f.getY()), pivot, k);
            f.setX(p.x());
            f.setY(p.y());
        }
    }

    private static Point2D scaledPoint(Point2D p, Point2D pivot, double k) {
        return new Point2D(pivot.x() + (p.x() - pivot.x()) * k, pivot.y() + (p.y() - pivot.y()) * k);
    }

    public boolean isEmpty() {
        return walls.isEmpty() && rooms.isEmpty() && furniture.isEmpty();
    }

    // ------------------------------------------------------------------
    // 충돌 검사
    // ------------------------------------------------------------------

    /** 벽이 실제로 막고 있는 부분(문 자리는 비움)을 사각형들로. 창문은 아래쪽 벽이 남아 있으므로 막힌 것으로 본다. */
    public List<List<Point2D>> wallSolids(Wall w) {
        List<List<Point2D>> out = new ArrayList<>();
        double len = w.length();
        if (len < 1) return out;
        double cur = 0;
        for (Opening o : openingsOf(w)) {
            if (o.type() != Opening.Type.DOOR) continue;
            double a = Math.max(o.offset(), cur), b = Math.min(o.endOffset(), len);
            if (b <= a) continue;
            if (a > cur) out.add(Geometry.thickLine(w.pointAt(cur), w.pointAt(a), w.thickness()));
            cur = b;
        }
        if (cur < len) out.add(Geometry.thickLine(w.pointAt(cur), w.pointAt(len), w.thickness()));
        return out;
    }

    /** 이 가구가 다른 가구나 벽과 겹치는지. */
    public boolean collides(Furniture f) {
        List<Point2D> poly = f.corners();
        for (Furniture other : furniture) {
            if (other != f && Geometry.overlap(poly, other.corners())) return true;
        }
        for (Wall w : walls) {
            for (List<Point2D> solid : wallSolids(w)) {
                if (Geometry.overlap(poly, solid)) return true;
            }
        }
        return false;
    }

    /** 겹쳐 있는 모든 가구 (동일성 기준 집합). */
    public Set<Furniture> collidingFurniture() {
        Set<Furniture> set = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Furniture f : furniture) {
            if (collides(f)) set.add(f);
        }
        return set;
    }
}
