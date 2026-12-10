package com.roomplanner.model;

import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * 육면체 전개도(6면 실루엣)에서 교집합(Visual Hull)으로 깎아낸 3D 복셀 형상 데이터.
 *
 * 좌표 규칙 (FurnitureModels / 3D 모델 기준):
 *   ix: 0 .. nx-1  → 왼쪽(-X)에서 오른쪽(+X)
 *   iy: 0 .. ny-1  → 바닥(0)에서 천장(-Y, 높이 H)
 *   iz: 0 .. nz-1  → 뒷면(-Z)에서 앞면(+Z)
 *
 * colors[idx] == 0 이면 빈 공간, 0 이 아니면 (0xFF000000 | rgb) 색상이 채워진 복셀.
 */
public final class CustomShape {

    /** 전개도의 6개 면. */
    public enum Face {
        TOP("윗면"),
        LEFT("왼쪽"),
        FRONT("앞면"),
        RIGHT("오른쪽"),
        BACK("뒷면"),
        BOTTOM("아랫면");

        public final String label;
        Face(String label) { this.label = label; }
    }

    private final int nx, ny, nz;
    private final int[] voxels; // length = nx * ny * nz, 0 = empty, else 0xFF000000 | rgb

    public CustomShape(int nx, int ny, int nz, int[] voxels) {
        if (nx <= 0 || ny <= 0 || nz <= 0) throw new IllegalArgumentException("해상도는 양수여야 합니다.");
        if (voxels.length != nx * ny * nz) throw new IllegalArgumentException("복셀 배열 크기 불일치");
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        this.voxels = voxels.clone();
    }

    public int getNx() { return nx; }
    public int getNy() { return ny; }
    public int getNz() { return nz; }

    public boolean isFilled(int ix, int iy, int iz) {
        if (ix < 0 || ix >= nx || iy < 0 || iy >= ny || iz < 0 || iz >= nz) return false;
        return voxels[index(ix, iy, iz)] != 0;
    }

    public int getRgb(int ix, int iy, int iz) {
        int v = voxels[index(ix, iy, iz)];
        return v == 0 ? 0 : (v & 0xFFFFFF);
    }

    public int filledCount() {
        int c = 0;
        for (int v : voxels) if (v != 0) c++;
        return c;
    }

    public boolean isEmpty() {
        for (int v : voxels) if (v != 0) return false;
        return true;
    }

    /** 2D 평면도 표시용: 위에서 내려다봤을 때 (ix, iz) 열에 채워진 복셀이 있으면 가장 위쪽 색(0xFF000000|rgb), 없으면 0. */
    public int topDownColor(int ix, int iz) {
        for (int iy = ny - 1; iy >= 0; iy--) {
            int v = voxels[index(ix, iy, iz)];
            if (v != 0) return v;
        }
        return 0;
    }

    private int index(int ix, int iy, int iz) {
        return (iy * nz + iz) * nx + ix;
    }

    // ------------------------------------------------------------------
    // 해상도 계산 및 6면 실루엣 교집합 생성
    // ------------------------------------------------------------------

    /** 가구 치수(W, D, H mm)에 비례하는 복셀 해상도 {nx, ny, nz}를 계산한다. */
    public static int[] computeResolution(double widthMm, double depthMm, double heightMm, int maxCells) {
        double maxDim = Math.max(1.0, Math.max(widthMm, Math.max(depthMm, heightMm)));
        int nx = clampInt((int) Math.round(widthMm / maxDim * maxCells), 4, maxCells);
        int ny = clampInt((int) Math.round(heightMm / maxDim * maxCells), 4, maxCells);
        int nz = clampInt((int) Math.round(depthMm / maxDim * maxCells), 4, maxCells);
        return new int[]{nx, ny, nz};
    }

    /**
     * 6개 면의 이미지(없거나 아무것도 안 그려진 면은 제약 없음으로 취급)를 교집합해 3D 복셀 형상을 만든다.
     *
     * @param faceImages Face.ordinal() 순서의 6개 이미지 (null 가능)
     * @param widthMm 가로(mm)
     * @param depthMm 깊이(mm)
     * @param heightMm 높이(mm)
     * @param defaultRgb 색 정보가 없을 때 사용할 기본 RGB
     * @param fillEnclosedOutlines true이면 각 면에서 테두리 밖 배경을 flood-fill해 닫힌 외곽선 내부를 자동 채움
     */
    public static CustomShape fromNetFaces(BufferedImage[] faceImages,
                                           double widthMm, double depthMm, double heightMm,
                                           int defaultRgb, boolean fillEnclosedOutlines) {
        int[] res = computeResolution(widthMm, depthMm, heightMm, 20);
        int nx = res[0], ny = res[1], nz = res[2];

        // 각 면을 해당 복셀 해상도에 맞춰 샘플링
        FaceGrid top = sampleFace(faceImages[Face.TOP.ordinal()], nx, nz, fillEnclosedOutlines);
        FaceGrid bottom = sampleFace(faceImages[Face.BOTTOM.ordinal()], nx, nz, fillEnclosedOutlines);
        FaceGrid front = sampleFace(faceImages[Face.FRONT.ordinal()], nx, ny, fillEnclosedOutlines);
        FaceGrid back = sampleFace(faceImages[Face.BACK.ordinal()], nx, ny, fillEnclosedOutlines);
        FaceGrid left = sampleFace(faceImages[Face.LEFT.ordinal()], nz, ny, fillEnclosedOutlines);
        FaceGrid right = sampleFace(faceImages[Face.RIGHT.ordinal()], nz, ny, fillEnclosedOutlines);

        int[] voxels = new int[nx * ny * nz];
        int fallback = 0xFF000000 | (defaultRgb & 0xFFFFFF);

        for (int iy = 0; iy < ny; iy++) {
            int rowFromTop = ny - 1 - iy;
            double nyPos = (iy + 0.5) / ny;
            for (int iz = 0; iz < nz; iz++) {
                double nzPos = (iz + 0.5) / nz;
                for (int ix = 0; ix < nx; ix++) {
                    double nxPos = (ix + 0.5) / nx;

                    // 1) 실루엣 교집합 판정 (그려진 면만 제약 조건으로 적용)
                    if (front.hasInk && !front.mask[rowFromTop * nx + ix]) continue;
                    if (back.hasInk && !back.mask[rowFromTop * nx + (nx - 1 - ix)]) continue;
                    if (left.hasInk && !left.mask[rowFromTop * nz + iz]) continue;
                    if (right.hasInk && !right.mask[rowFromTop * nz + (nz - 1 - iz)]) continue;
                    if (top.hasInk && !top.mask[iz * nx + ix]) continue;
                    if (bottom.hasInk && !bottom.mask[(nz - 1 - iz) * nx + ix]) continue;

                    // 2) 살아남은 복셀의 색상 결정: 가장 가까운 그려진 면의 색 선택
                    int color = pickVoxelColor(
                            nxPos, nyPos, nzPos,
                            front, front.hasInk ? front.color[rowFromTop * nx + ix] : 0,
                            back, back.hasInk ? back.color[rowFromTop * nx + (nx - 1 - ix)] : 0,
                            left, left.hasInk ? left.color[rowFromTop * nz + iz] : 0,
                            right, right.hasInk ? right.color[rowFromTop * nz + (nz - 1 - iz)] : 0,
                            top, top.hasInk ? top.color[iz * nx + ix] : 0,
                            bottom, bottom.hasInk ? bottom.color[(nz - 1 - iz) * nx + ix] : 0,
                            fallback
                    );
                    voxels[(iy * nz + iz) * nx + ix] = color;
                }
            }
        }

        return new CustomShape(nx, ny, nz, voxels);
    }

    /**
     * 직육면체 부품들을 쌓아 복셀 형상을 만든다. 부품 전체를 감싸는 상자가 가구 크기가 된다
     * (가장 작은 모서리가 원점이 되도록 자동으로 옮긴다). 뒤에 있는 부품이 앞의 부품 색을 덮는다.
     * 칸보다 얇은 부품도 최소 한 칸은 채워서 사라지지 않게 한다.
     *
     * @return 부품이 없으면 null
     */
    public static CustomShape fromParts(List<BoxPart> parts, int maxCells) {
        double[] b = BoxPart.bounds(parts);
        if (b == null) return null;
        int[] res = computeResolution(b[3], b[4], b[5], maxCells);
        int nx = res[0], ny = res[1], nz = res[2];
        double cellX = b[3] / nx, cellY = b[5] / ny, cellZ = b[4] / nz;   // ix↔x, iy↔z(높이), iz↔y(깊이)

        int[] voxels = new int[nx * ny * nz];
        for (BoxPart p : parts) {
            int[] rx = cellRange(p.x - b[0], p.x - b[0] + p.w, cellX, nx);
            int[] ry = cellRange(p.z - b[2], p.z - b[2] + p.h, cellY, ny);
            int[] rz = cellRange(p.y - b[1], p.y - b[1] + p.d, cellZ, nz);
            int color = 0xFF000000 | (p.rgb & 0xFFFFFF);
            for (int iy = ry[0]; iy < ry[1]; iy++) {
                for (int iz = rz[0]; iz < rz[1]; iz++) {
                    for (int ix = rx[0]; ix < rx[1]; ix++) {
                        voxels[(iy * nz + iz) * nx + ix] = color;
                    }
                }
            }
        }
        return new CustomShape(nx, ny, nz, voxels);
    }

    /** [from, to) mm 구간이 덮는 칸 범위 {시작, 끝(미포함)}. 항상 한 칸 이상. */
    private static int[] cellRange(double from, double to, double cell, int n) {
        int a = clampInt((int) Math.round(from / cell), 0, n - 1);
        int b = clampInt((int) Math.round(to / cell), a + 1, n);
        return new int[]{a, b};
    }

    private static int pickVoxelColor(
            double nxPos, double nyPos, double nzPos,
            FaceGrid front, int cFront,
            FaceGrid back, int cBack,
            FaceGrid left, int cLeft,
            FaceGrid right, int cRight,
            FaceGrid top, int cTop,
            FaceGrid bottom, int cBottom,
            int fallback) {
        double bestDist = Double.MAX_VALUE;
        int bestColor = 0;

        if (front.hasInk && cFront != 0 && (1.0 - nzPos) < bestDist) { bestDist = 1.0 - nzPos; bestColor = cFront; }
        if (back.hasInk && cBack != 0 && nzPos < bestDist) { bestDist = nzPos; bestColor = cBack; }
        if (left.hasInk && cLeft != 0 && nxPos < bestDist) { bestDist = nxPos; bestColor = cLeft; }
        if (right.hasInk && cRight != 0 && (1.0 - nxPos) < bestDist) { bestDist = 1.0 - nxPos; bestColor = cRight; }
        if (top.hasInk && cTop != 0 && (1.0 - nyPos) < bestDist) { bestDist = 1.0 - nyPos; bestColor = cTop; }
        if (bottom.hasInk && cBottom != 0 && nyPos < bestDist) { bestDist = nyPos; bestColor = cBottom; }

        return bestColor != 0 ? bestColor : fallback;
    }

    private record FaceGrid(boolean hasInk, boolean[] mask, int[] color) {}

    private static FaceGrid sampleFace(BufferedImage img, int gw, int gh, boolean fillEnclosed) {
        boolean[] mask = new boolean[gw * gh];
        int[] color = new int[gw * gh];
        if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
            return new FaceGrid(false, mask, color);
        }

        int iw = img.getWidth();
        int ih = img.getHeight();
        boolean anyInk = false;

        for (int gy = 0; gy < gh; gy++) {
            int y0 = (int) Math.floor((double) gy * ih / gh);
            int y1 = Math.max(y0 + 1, (int) Math.floor((double) (gy + 1) * ih / gh));
            y1 = Math.min(ih, y1);
            for (int gx = 0; gx < gw; gx++) {
                int x0 = (int) Math.floor((double) gx * iw / gw);
                int x1 = Math.max(x0 + 1, (int) Math.floor((double) (gx + 1) * iw / gw));
                x1 = Math.min(iw, x1);

                int inkCount = 0;
                int total = 0;
                long rSum = 0, gSum = 0, bSum = 0;

                for (int py = y0; py < y1; py++) {
                    for (int px = x0; px < x1; px++) {
                        total++;
                        int argb = img.getRGB(px, py);
                        if (isInkPixel(argb)) {
                            inkCount++;
                            rSum += (argb >> 16) & 0xFF;
                            gSum += (argb >> 8) & 0xFF;
                            bSum += argb & 0xFF;
                        }
                    }
                }

                // 셀 내 15% 이상 그려져 있으면 유효 실루엣으로 간주
                if (inkCount > 0 && inkCount * 100 >= total * 15) {
                    int idx = gy * gw + gx;
                    mask[idx] = true;
                    int r = (int) (rSum / inkCount);
                    int g = (int) (gSum / inkCount);
                    int b = (int) (bSum / inkCount);
                    color[idx] = 0xFF000000 | quantizeRgb((r << 16) | (g << 8) | b);
                    anyInk = true;
                }
            }
        }

        if (anyInk && fillEnclosed) {
            fillInterior(mask, color, gw, gh);
        }
        return new FaceGrid(anyInk, mask, color);
    }

    /** 투명하거나 거의 흰색(배경)이 아닌 픽셀을 '그려진 잉크'로 판정. */
    public static boolean isInkPixel(int argb) {
        int a = (argb >>> 24) & 0xFF;
        if (a < 40) return false;
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        // 흰색 배경(R,G,B 모두 242 이상)은 빈 공간으로 취급
        return !(r >= 242 && g >= 242 && b >= 242);
    }

    /** 외곽선만 그린 도면 지원: 바깥쪽 빈 공간을 flood-fill하고, 닫힌 내부 빈 공간을 채운다. */
    private static void fillInterior(boolean[] mask, int[] color, int gw, int gh) {
        boolean[] outside = new boolean[gw * gh];
        Deque<Integer> q = new ArrayDeque<>();

        for (int x = 0; x < gw; x++) {
            enqueueIfEmpty(mask, outside, q, x, 0, gw);
            enqueueIfEmpty(mask, outside, q, x, gh - 1, gw);
        }
        for (int y = 0; y < gh; y++) {
            enqueueIfEmpty(mask, outside, q, 0, y, gw);
            enqueueIfEmpty(mask, outside, q, gw - 1, y, gw);
        }

        int[] dx = {1, -1, 0, 0};
        int[] dy = {0, 0, 1, -1};
        while (!q.isEmpty()) {
            int cur = q.poll();
            int cx = cur % gw, cy = cur / gw;
            for (int k = 0; k < 4; k++) {
                int nx = cx + dx[k], ny = cy + dy[k];
                if (nx >= 0 && nx < gw && ny >= 0 && ny < gh) {
                    enqueueIfEmpty(mask, outside, q, nx, ny, gw);
                }
            }
        }

        // 내부 대표 색 추출
        int fillCol = 0;
        for (int c : color) {
            if (c != 0) { fillCol = c; break; }
        }
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i] && !outside[i]) {
                mask[i] = true;
                color[i] = fillCol;
            }
        }
    }

    private static void enqueueIfEmpty(boolean[] mask, boolean[] outside, Deque<Integer> q, int x, int y, int gw) {
        int idx = y * gw + x;
        if (!mask[idx] && !outside[idx]) {
            outside[idx] = true;
            q.add(idx);
        }
    }

    /** 3D 메쉬 재질 수를 적절히 유지하기 위해 색상을 채널당 16단계(4비트)로 양자화한다. */
    private static int quantizeRgb(int rgb) {
        int r = ((rgb >> 16) & 0xFF);
        int g = ((rgb >> 8) & 0xFF);
        int b = (rgb & 0xFF);
        r = Math.min(255, ((r + 8) / 16) * 16);
        g = Math.min(255, ((g + 8) / 16) * 16);
        b = Math.min(255, ((b + 8) / 16) * 16);
        return (r << 16) | (g << 8) | b;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ------------------------------------------------------------------
    // 직렬화 (PlanIO .rplan 및 Undo/3D 스냅샷용 — 탭/줄바꿈 없는 RLE 문자열)
    // ------------------------------------------------------------------

    public String encode() {
        StringBuilder sb = new StringBuilder();
        sb.append(nx).append(':').append(ny).append(':').append(nz).append(';');
        int i = 0;
        while (i < voxels.length) {
            int val = voxels[i] == 0 ? 0 : (voxels[i] & 0xFFFFFF) | 0x1000000; // bit 24 marks filled (so pure black #000000 is distinguished from empty 0)
            int run = 1;
            while (i + run < voxels.length) {
                int next = voxels[i + run] == 0 ? 0 : (voxels[i + run] & 0xFFFFFF) | 0x1000000;
                if (next != val) break;
                run++;
            }
            if (i > 0) sb.append(',');
            if (val == 0) {
                sb.append('_');
            } else {
                sb.append(String.format("%06x", val & 0xFFFFFF));
            }
            if (run > 1) sb.append('*').append(run);
            i += run;
        }
        return sb.toString();
    }

    public static CustomShape decode(String s) {
        int semi = s.indexOf(';');
        if (semi < 0) throw new IllegalArgumentException("잘못된 CustomShape 형식");
        String[] dims = s.substring(0, semi).split(":");
        int nx = Integer.parseInt(dims[0]);
        int ny = Integer.parseInt(dims[1]);
        int nz = Integer.parseInt(dims[2]);
        int[] voxels = new int[nx * ny * nz];

        String body = s.substring(semi + 1);
        int pos = 0;
        if (!body.isEmpty()) {
            for (String token : body.split(",")) {
                int star = token.indexOf('*');
                String valStr = star >= 0 ? token.substring(0, star) : token;
                int run = star >= 0 ? Integer.parseInt(token.substring(star + 1)) : 1;
                int val = valStr.equals("_") ? 0 : (0xFF000000 | Integer.parseInt(valStr, 16));
                int end = Math.min(voxels.length, pos + run);
                Arrays.fill(voxels, pos, end, val);
                pos = end;
            }
        }
        return new CustomShape(nx, ny, nz, voxels);
    }
}
