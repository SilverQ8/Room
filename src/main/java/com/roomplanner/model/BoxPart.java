package com.roomplanner.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 커스텀 가구를 이루는 직육면체 부품 하나 (상판, 다리, 등받이 ...). 단위는 mm.
 *
 * 좌표 규칙 (가구 자체 기준, 모서리가 가장 작은 쪽):
 *   x : 왼쪽 → 오른쪽
 *   y : 뒤쪽 → 앞쪽  (CustomShape의 iz와 같은 방향)
 *   z : 바닥 → 위쪽  (CustomShape의 iy와 같은 방향)
 *
 * 단순한 데이터 묶음이라 필드를 그대로 연다. 편집창이 값을 바로 읽고 쓴다.
 */
public final class BoxPart {

    public String name;
    public double x, y, z;   // 최소 모서리 위치
    public double w, d, h;   // 가로(x), 깊이(y), 높이(z)
    public int rgb;

    public BoxPart(String name, double x, double y, double z, double w, double d, double h, int rgb) {
        this.name = name;
        this.x = x;
        this.y = y;
        this.z = z;
        this.w = w;
        this.d = d;
        this.h = h;
        this.rgb = rgb & 0xFFFFFF;
    }

    public BoxPart copy() {
        return new BoxPart(name, x, y, z, w, d, h, rgb);
    }

    @Override public String toString() { return name; }

    /** 부품 전체를 감싸는 상자: {minX, minY, minZ, 가로, 깊이, 높이}. 부품이 없으면 null. */
    public static double[] bounds(List<BoxPart> parts) {
        if (parts.isEmpty()) return null;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        for (BoxPart p : parts) {
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x + p.w);
            maxY = Math.max(maxY, p.y + p.d);
            maxZ = Math.max(maxZ, p.z + p.h);
        }
        return new double[]{minX, minY, minZ, maxX - minX, maxY - minY, maxZ - minZ};
    }

    // ------------------------------------------------------------------
    // 예시 (mm)
    // ------------------------------------------------------------------

    /** 이름: 의자, 책상, 책장, 소파. 모르는 이름이면 빈 목록. */
    public static List<BoxPart> preset(String name) {
        List<BoxPart> out = new ArrayList<>();
        switch (name) {
            case "의자" -> {
                int wood = 0x5C4033, seat = 0x4A90E2;
                out.add(new BoxPart("좌판", 0, 0, 430, 500, 500, 40, seat));
                out.add(new BoxPart("등받이", 0, 0, 470, 500, 40, 380, seat));
                out.add(new BoxPart("다리 뒤왼쪽", 0, 0, 0, 40, 40, 430, wood));
                out.add(new BoxPart("다리 뒤오른쪽", 460, 0, 0, 40, 40, 430, wood));
                out.add(new BoxPart("다리 앞왼쪽", 0, 460, 0, 40, 40, 430, wood));
                out.add(new BoxPart("다리 앞오른쪽", 460, 460, 0, 40, 40, 430, wood));
            }
            case "책상" -> {
                int top = 0x8B5A2B, leg = 0x37474F;
                out.add(new BoxPart("상판", 0, 0, 710, 1200, 600, 40, top));
                out.add(new BoxPart("다리 뒤왼쪽", 0, 0, 0, 50, 50, 710, leg));
                out.add(new BoxPart("다리 뒤오른쪽", 1150, 0, 0, 50, 50, 710, leg));
                out.add(new BoxPart("다리 앞왼쪽", 0, 550, 0, 50, 50, 710, leg));
                out.add(new BoxPart("다리 앞오른쪽", 1150, 550, 0, 50, 50, 710, leg));
            }
            case "책장" -> {
                int wood = 0xD8C2A8;
                out.add(new BoxPart("왼쪽 판", 0, 0, 0, 30, 300, 1800, wood));
                out.add(new BoxPart("오른쪽 판", 770, 0, 0, 30, 300, 1800, wood));
                for (int i = 0; i < 5; i++) {
                    double z = i == 4 ? 1770 : i * 400;
                    out.add(new BoxPart("선반 " + (i + 1), 30, 0, z, 740, 300, 30, wood));
                }
                out.add(new BoxPart("뒷판", 30, 0, 0, 740, 20, 1800, 0xB89B7A));
            }
            case "소파" -> {
                int fabric = 0x5C6BC0, leg = 0x37474F;
                out.add(new BoxPart("방석", 0, 0, 100, 1800, 850, 300, fabric));
                out.add(new BoxPart("등받이", 0, 0, 400, 1800, 200, 400, fabric));
                out.add(new BoxPart("왼쪽 팔걸이", 0, 200, 400, 200, 650, 150, fabric));
                out.add(new BoxPart("오른쪽 팔걸이", 1600, 200, 400, 200, 650, 150, fabric));
                out.add(new BoxPart("다리 뒤왼쪽", 40, 40, 0, 60, 60, 100, leg));
                out.add(new BoxPart("다리 뒤오른쪽", 1700, 40, 0, 60, 60, 100, leg));
                out.add(new BoxPart("다리 앞왼쪽", 40, 750, 0, 60, 60, 100, leg));
                out.add(new BoxPart("다리 앞오른쪽", 1700, 750, 0, 60, 60, 100, leg));
            }
            default -> { }
        }
        return out;
    }
}
