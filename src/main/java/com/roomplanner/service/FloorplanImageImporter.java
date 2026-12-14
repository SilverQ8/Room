package com.roomplanner.service;

import com.roomplanner.model.Opening;
import com.roomplanner.model.Plan;
import com.roomplanner.model.Point2D;
import com.roomplanner.model.Room;
import com.roomplanner.model.Wall;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 평면도 이미지(JPG/PNG)에서 굵은 벽체를 자동 인식하여 벽(Wall) + 문/창문(Opening) + 방(Room)으로 바꿔 주는 서비스.
 *
 * <p>처리 순서
 * <ol>
 *   <li><b>얇은 선 지우기</b>: 밝기 영상에 '그레이스케일 클로징'(최대값 필터 → 최소값 필터)을 걸어 치수선·글자·가구 윤곽처럼
 *       얇은 선은 배경 밝기로 지우고 굵은 어두운 덩어리(벽)만 남긴다. 이 영상에서 {@code 값 < 임계값} 인 픽셀은
 *       '임계값 이진화 → 모폴로지 열기'와 정확히 같은 결과다.</li>
 *   <li><b>밝기 임계값 자동 선택</b>: 같은 영상의 밝기 분포에서 '벽 색깔 덩어리'를 찾아 그 위쪽 골짜기에 임계값을 둔다.
 *       검정 벽이든, 회색 벽이든, 연한 색 칠이 있는 도면이든 한 번에 맞춘다. (직접 값을 주면 수동 모드)</li>
 *   <li><b>벽 중심선 추출</b>: 가로/세로 스캔 밴드로 벽 조각을 뽑고, 같은 선 병합 · 교차점 스냅을 한다.</li>
 *   <li><b>연결된 벽 덩어리만 남기기</b>: 이어진 벽 네트워크 중 큰 것만 남겨 큰 글자·기둥·화살표 같은 잔재를 버린다.</li>
 *   <li>({@link #toPlan}) <b>벽 두께 실측</b>, <b>문·창문</b>(벽이 끊어진 자리를 이어 붙이고 그림 모양으로 구분),
 *       <b>방</b>(벽으로 닫힌 공간)을 만든다.</li>
 * </ol>
 */
public class FloorplanImageImporter {

    /** luminanceThreshold / erodeRadius 에 이 값을 주면 이미지를 보고 자동으로 정한다. */
    public static final int AUTO = 0;

    private static final int DEFAULT_THRESHOLD = 105;
    /** 문·창이 될 수 있는 벽 끊김 폭 (mm). 이보다 좁거나 넓은 끊김은 그냥 끊긴 벽으로 둔다. */
    private static final double OPENING_MIN_MM = 500.0;
    private static final double OPENING_MAX_MM = 3200.0;
    /** 방 색 (PlanEditor.PALETTE 와 같은 순서). */
    private static final int[] ROOM_PALETTE = {0xF4C7C3, 0xC6E0B4, 0xBDD7EE, 0xFFE699, 0xD9C3E8, 0xF8CBAD};
    /** 이 면적(m²)보다 작은 닫힌 공간은 방으로 치지 않는다 (기둥 사이 틈, 벽 틈새 등). */
    private static final double MIN_ROOM_AREA_M2 = 0.8;

    public record Params(
            int luminanceThreshold,  // 0(AUTO)이면 자동. 아니면 이 값보다 어두운 픽셀이 벽 후보 (1..255)
            int erodeRadius,         // 0(AUTO)이면 자동(2, 벽이 얇으면 1). 아니면 이 반경 이하의 얇은 선을 제거 (1..6)
            int minWallLengthPx,     // 최소 벽 길이(px) (기본 28)
            int maxWallThickPx,      // 최대 벽 두께(px), 너무 두꺼운 검정 블록 배제 (기본 44)
            boolean mainNetworkOnly  // true: 이어진 벽 덩어리 중 큰 것만 남김 (글자·기둥·화살표 잔재 제거)
    ) {
        /** 예전 코드와의 호환: 값을 직접 준 수동 모드 (네트워크 필터 없음, 검정·회색 도면에서는 예전 동작 그대로). */
        public Params(int luminanceThreshold, int erodeRadius, int minWallLengthPx, int maxWallThickPx) {
            this(luminanceThreshold, erodeRadius, minWallLengthPx, maxWallThickPx, false);
        }

        /** 기본값: 임계값·침식 반경 자동 + 연결된 벽 덩어리 필터. */
        public static Params defaults() {
            return new Params(AUTO, AUTO, 28, 44, true);
        }

        public boolean autoThreshold() { return luminanceThreshold <= 0; }

        public boolean autoErode() { return erodeRadius <= 0; }
    }

    /** toPlan 에서 어디까지 자동으로 만들지. */
    public record PlanOptions(boolean measureThickness, boolean detectOpenings, boolean detectRooms) {
        /** 예전 동작: 벽만, 두께는 입력값 하나로 통일. */
        public static PlanOptions wallsOnly() { return new PlanOptions(false, false, false); }

        /** 두께 실측 + 문/창 + 방 모두. */
        public static PlanOptions all() { return new PlanOptions(true, true, true); }
    }

    /** 픽셀 좌표계로 추출된 벽 선분 (미리보기 및 mm 스케일 변환용). */
    public record PixelSegment(double x1, double y1, double x2, double y2, double thickPx, boolean horizontal) {
        public double lengthPx() {
            return Math.hypot(x2 - x1, y2 - y1);
        }
    }

    public record DetectionResult(
            BufferedImage normalizedImage,
            double scaleFromOriginal, // normalizedPx / originalPx
            List<PixelSegment> segments,
            int usedThreshold,        // 실제로 쓴 밝기 임계값 (알 수 없으면 -1)
            int usedErodeRadius       // 실제로 쓴 침식 반경 (알 수 없으면 -1)
    ) {
        public DetectionResult(BufferedImage normalizedImage, double scaleFromOriginal, List<PixelSegment> segments) {
            this(normalizedImage, scaleFromOriginal, segments, -1, -1);
        }
    }

    /** 후처리용 벽 한 줄(픽셀 좌표). 가로벽이면 axis=y, a..b=x 범위 / 세로벽이면 axis=x, a..b=y 범위. */
    static final class Line {
        final boolean horizontal;
        double axis;
        double a;
        double b;
        double thick;
        /** 끊어진 자리를 이어 붙인 구간들 [시작, 끝] (벽을 따라 잰 px). 문·창문 후보. */
        final List<double[]> gaps = new ArrayList<>();

        Line(boolean horizontal, double axis, double a, double b, double thick) {
            this.horizontal = horizontal;
            this.axis = axis;
            this.a = a;
            this.b = b;
            this.thick = thick;
        }

        static Line of(PixelSegment s) {
            return s.horizontal()
                    ? new Line(true, s.y1(), Math.min(s.x1(), s.x2()), Math.max(s.x1(), s.x2()), s.thickPx())
                    : new Line(false, s.x1(), Math.min(s.y1(), s.y2()), Math.max(s.y1(), s.y2()), s.thickPx());
        }

        double length() { return b - a; }

        double x(double along) { return horizontal ? along : axis; }

        double y(double along) { return horizontal ? axis : along; }
    }

    // ----------------------------------------------------------------------
    // 1단계: 이미지 → 벽 선분 (픽셀)
    // ----------------------------------------------------------------------

    /** 이미지를 적절한 해상도(긴 변 최대 1200px)로 정규화한 뒤 벽 선분들을 추출한다. */
    public DetectionResult detectWalls(BufferedImage original, Params params) {
        int origW = original.getWidth();
        int origH = original.getHeight();
        int maxDim = Math.max(origW, origH);
        double ratio = (maxDim > 1200) ? (1200.0 / maxDim) : 1.0;

        int w = Math.max(1, (int) Math.round(origW * ratio));
        int h = Math.max(1, (int) Math.round(origH * ratio));

        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        // 투명 PNG 는 흰 바탕 위에 올린 것으로 본다 (그냥 그리면 투명 부분이 검정이 된다).
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(original, 0, 0, w, h, null);
        g.dispose();

        int[] lum = darkness(img);

        Extraction best;
        if (params.autoErode()) {
            best = extract(lum, w, h, params, 2);
            // 벽이 5px 미만으로 얇으면 반경 2 열기에 지워진다. 반경 1 로 해 봐서, 반경 2 결과에 없던
            // '긴 벽'이 상당히 더 나오면 (얇은 벽이 있다는 뜻) 그쪽을 쓴다. 글자 잔재는 짧고 안 이어져서 걸러진다.
            Extraction thin = extract(lum, w, h, params, 1);
            double extra = uncoveredLongLength(thin.segments, best.segments);
            if (extra >= 0.25 * Math.max(best.totalLength, 0.5 * w)) {
                best = thin;
            } else if (extra > 0) {
                // 얇은 벽이 일부만 있을 때(외벽은 굵고 칸막이만 얇은 도면): 반경 2 결과에 없는 '긴 얇은 벽'만 골라 더한다.
                best = addThinWalls(best, thin, params);
            }
        } else {
            best = extract(lum, w, h, params, Math.max(1, Math.min(6, params.erodeRadius())));
        }
        return new DetectionResult(img, ratio, best.segments, best.threshold, best.radius);
    }

    /** cand 중 길이 60px 이상인 선분에서, base 의 어떤 선분 가까이(6px+두께/2)에도 없는 부분의 길이 합. */
    private static double uncoveredLongLength(List<PixelSegment> cand, List<PixelSegment> base) {
        double sum = 0;
        for (PixelSegment s : cand) {
            if (s.lengthPx() < 60) continue;
            sum += s.lengthPx() * uncoveredFraction(s, base);
        }
        return sum;
    }

    /** s 를 따라 찍은 점 중 base 의 어떤 선분 가까이(6px+두께/2)에도 없는 점의 비율 (0..1). */
    private static double uncoveredFraction(PixelSegment s, List<PixelSegment> base) {
        int n = Math.max(2, (int) (s.lengthPx() / 4));
        int uncovered = 0;
        for (int i = 0; i <= n; i++) {
            double t = i / (double) n;
            double x = s.x1() + t * (s.x2() - s.x1());
            double y = s.y1() + t * (s.y2() - s.y1());
            boolean covered = false;
            for (PixelSegment b : base) {
                double dx = Math.max(Math.max(Math.min(b.x1(), b.x2()) - x, 0), x - Math.max(b.x1(), b.x2()));
                double dy = Math.max(Math.max(Math.min(b.y1(), b.y2()) - y, 0), y - Math.max(b.y1(), b.y2()));
                if (Math.hypot(dx, dy) <= 6 + b.thickPx() / 2) { covered = true; break; }
            }
            if (!covered) uncovered++;
        }
        return uncovered / (n + 1.0);
    }

    /**
     * 반경 2 로 뽑은 결과에, 반경 1 로만 보이는 '긴(≥50px) 얇은 벽'을 더한다.
     * 얇은 칸막이(4~5px)는 반경 2 열기에 지워지지만 굵은 글자 획(3~4px)은 반경 1 에서도 길이가 짧아 이 조건에 못 든다.
     * 더한 뒤에는 교차점을 다시 맞추고 연결된 벽 덩어리 필터를 한 번 더 건다.
     */
    private Extraction addThinWalls(Extraction base, Extraction thin, Params p) {
        List<PixelSegment> extras = new ArrayList<>();
        for (PixelSegment s : thin.segments) {
            if (s.lengthPx() < 50) continue;
            double frac = uncoveredFraction(s, base.segments);
            // 반경 2 결과에 없는 부분이 30px 이상이면 더한다 (일부가 겹쳐도 됨: 굵은 벽에서 얇은 칸막이가 이어지는 경우)
            if (frac >= 0.3 && s.lengthPx() * frac >= 30) extras.add(s);
        }
        if (extras.isEmpty()) return base;
        List<PixelSegment> all = new ArrayList<>(base.segments);
        all.addAll(extras);
        List<PixelSegment> horiz = new ArrayList<>(), vert = new ArrayList<>();
        for (PixelSegment s : all) (s.horizontal() ? horiz : vert).add(s);
        List<PixelSegment> merged = new ArrayList<>(mergeCollinear(horiz, true, 8.0, 12.0));   // 겹친 조각은 한 줄로
        merged.addAll(mergeCollinear(vert, false, 8.0, 12.0));
        merged = snapIntersections(merged, 22.0);
        if (p.mainNetworkOnly()) merged = keepMainNetwork(dropLoneShort(merged, p.minWallLengthPx()));
        return new Extraction(merged, base.threshold, thin.radius, totalLength(merged));
    }

    private record Extraction(List<PixelSegment> segments, int threshold, int radius, double totalLength) {}

    private Extraction extract(int[] lum, int w, int h, Params p, int rad) {
        int[] closed = closing(lum, w, h, rad);
        int thr = p.autoThreshold() ? autoThreshold(closed) : Math.min(255, p.luminanceThreshold());
        List<PixelSegment> segs = segmentsAt(closed, w, h, thr, p);
        // 자동 값이 아무것도 못 찾았으면 예전 기본값으로 한 번 더
        if (segs.isEmpty() && p.autoThreshold() && thr != DEFAULT_THRESHOLD) {
            thr = DEFAULT_THRESHOLD;
            segs = segmentsAt(closed, w, h, thr, p);
        }
        return new Extraction(segs, thr, rad, totalLength(segs));
    }

    private List<PixelSegment> segmentsAt(int[] closed, int w, int h, int thr, Params p) {
        boolean[][] mask = new boolean[h][w];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                mask[y][x] = closed[row + x] < thr;
            }
        }
        // 스마트 모드에서는 최소 길이의 40%(최소 10px)까지 낮춰 뽑되, 그 미만 길이의 짧은 조각은
        // 긴 벽에 닿아 있을 때만 남긴다 (문·창 틈 옆의 모서리 조각은 짧지만 벽의 일부다).
        int minLen = p.minWallLengthPx();
        int extractLen = p.mainNetworkOnly() ? Math.max(10, (int) Math.round(minLen * 0.4)) : minLen;
        List<PixelSegment> horiz = extractHorizontalWalls(mask, w, h, extractLen, p.maxWallThickPx());
        List<PixelSegment> vert = extractVerticalWalls(mask, w, h, extractLen, p.maxWallThickPx());

        List<PixelSegment> all = new ArrayList<>();
        all.addAll(mergeCollinear(horiz, true, 8.0, 12.0));
        all.addAll(mergeCollinear(vert, false, 8.0, 12.0));

        List<PixelSegment> snapped = snapIntersections(all, 22.0);
        if (!p.mainNetworkOnly()) return snapped;
        return keepMainNetwork(dropLoneShort(snapped, minLen));
    }

    /** 길이가 minLen 미만인 조각은, minLen 이상인 조각에 닿아 있을 때만 남긴다. */
    private static List<PixelSegment> dropLoneShort(List<PixelSegment> segs, int minLen) {
        List<PixelSegment> longOnes = new ArrayList<>();
        for (PixelSegment s : segs) if (s.lengthPx() >= minLen) longOnes.add(s);
        List<PixelSegment> out = new ArrayList<>(longOnes);
        for (PixelSegment s : segs) {
            if (s.lengthPx() >= minLen) continue;
            double[] r = rect(s, 3.0);
            for (PixelSegment l : longOnes) {
                double[] q = rect(l, 3.0);
                if (r[0] <= q[2] && q[0] <= r[2] && r[1] <= q[3] && q[1] <= r[3]) {
                    out.add(s);
                    break;
                }
            }
        }
        return out;
    }

    private static double totalLength(List<PixelSegment> segs) {
        double sum = 0;
        for (PixelSegment s : segs) sum += s.lengthPx();
        return sum;
    }

    static int[] luminance(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] rgb = img.getRGB(0, 0, w, h, null, 0, w);
        int[] lum = new int[w * h];
        for (int i = 0; i < lum.length; i++) {
            int p = rgb[i];
            lum[i] = (299 * ((p >> 16) & 0xFF) + 587 * ((p >> 8) & 0xFF) + 114 * (p & 0xFF)) / 1000;
        }
        return lum;
    }

    /**
     * 벽 후보를 가르는 '어두움' 값 영상.
     * 보통은 밝기(luminance)지만, 가장 어두운 3%(벽)가 검정·회색 같은 무채색이면 색 성분 중 가장 큰 값 max(R,G,B)를 쓴다.
     * 그러면 검정·회색 벽은 그대로 두면서, 갈색·초록·파랑으로 칠한 가구·식물·카펫은 밝게 취급되어 벽으로 오인되지 않는다.
     * 벽 자체가 색을 띤 도면(빨강·파랑 벽)은 밝기를 그대로 쓴다.
     */
    static int[] darkness(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] rgb = img.getRGB(0, 0, w, h, null, 0, w);
        int n = rgb.length;
        int[] lum = new int[n];
        int[] vmax = new int[n];
        int[] hist = new int[256];
        for (int i = 0; i < n; i++) {
            int p = rgb[i];
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            lum[i] = (299 * r + 587 * g + 114 * b) / 1000;
            vmax[i] = Math.max(r, Math.max(g, b));
            hist[lum[i]]++;
        }
        int want = Math.max(200, n / 33);
        int cutoff = 0, acc = 0;
        while (cutoff < 255) {
            acc += hist[cutoff];
            if (acc >= want) break;
            cutoff++;
        }
        long chromaSum = 0, count = 0;
        for (int i = 0; i < n; i++) {
            if (lum[i] > cutoff) continue;
            int p = rgb[i];
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            chromaSum += Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
            count++;
        }
        boolean neutralWalls = count == 0 || (double) chromaSum / count <= 40.0;
        return neutralWalls ? vmax : lum;
    }

    // ----------------------------------------------------------------------
    // 얇은 선 지우기: 그레이스케일 클로징 (최대값 필터 → 최소값 필터)
    // ----------------------------------------------------------------------

    /**
     * 반경 r 이하 두께의 어두운 선은 지워지고, 굵은 어두운 영역은 원래 어둡기를 유지하는 영상.
     * 임의의 t 에 대해 {@code closing(lum)[p] < t} 는 '(lum < t) 이진화 → 침식 → 팽창(열기)' 결과와 정확히 같다.
     * 영상 바깥은 밝은 값(255)으로 취급해, 예전 침식처럼 가장자리에서는 벽으로 치지 않는다.
     */
    static int[] closing(int[] lum, int w, int h, int r) {
        return windowFilter(windowFilter(lum, w, h, r, true), w, h, r, false);
    }

    private static int[] windowFilter(int[] src, int w, int h, int r, boolean takeMax) {
        int[] tmp = new int[src.length];
        int[] dst = new int[src.length];

        // 가로 방향: 한 줄씩 양쪽에 255 를 덧댄 배열에서 (2r+1) 칸 창
        int[] pad = new int[w + 2 * r];
        Arrays.fill(pad, 255);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            System.arraycopy(src, row, pad, r, w);
            for (int x = 0; x < w; x++) {
                int best = pad[x];
                for (int k = 1; k <= 2 * r; k++) {
                    int v = pad[x + k];
                    if (takeMax ? v > best : v < best) best = v;
                }
                tmp[row + x] = best;
            }
        }

        // 세로 방향: 출력 줄마다 위아래 줄을 한 줄씩 겹쳐 가며 합친다 (캐시 친화적)
        for (int y = 0; y < h; y++) {
            int out = y * w;
            if (takeMax) {
                boolean border = false;
                for (int k = -r; k <= r; k++) {
                    if (y + k < 0 || y + k >= h) { border = true; break; }
                }
                if (border) {                     // 창이 영상 밖(=255)을 포함 → 최대값은 255
                    Arrays.fill(dst, out, out + w, 255);
                    continue;
                }
                System.arraycopy(tmp, (y - r) * w, dst, out, w);
                for (int k = -r + 1; k <= r; k++) {
                    int in = (y + k) * w;
                    for (int x = 0; x < w; x++) {
                        int v = tmp[in + x];
                        if (v > dst[out + x]) dst[out + x] = v;
                    }
                }
            } else {
                Arrays.fill(dst, out, out + w, 255);       // 255 는 최소값에 영향이 없다
                for (int k = -r; k <= r; k++) {
                    int yy = y + k;
                    if (yy < 0 || yy >= h) continue;
                    int in = yy * w;
                    for (int x = 0; x < w; x++) {
                        int v = tmp[in + x];
                        if (v < dst[out + x]) dst[out + x] = v;
                    }
                }
            }
        }
        return dst;
    }

    // ----------------------------------------------------------------------
    // 밝기 임계값 자동 선택
    // ----------------------------------------------------------------------

    /**
     * 클로징된 영상의 밝기 분포에서 벽 색깔 덩어리를 찾아 임계값을 정한다.
     * 얇은 선이 이미 지워진 영상이라 분포에는 '바탕, 색 칠, 벽, 어두운 가구' 같은 넓은 면의 봉우리만 남는다.
     * <ul>
     *   <li>벽 덩어리 = 어두운(≤205) 봉우리 중 가장 어두우면서 질량이 가장 무거운 봉우리의 30% 이상인 것</li>
     *   <li>임계값 = 벽 봉우리 + min(70, 다음 밝은 봉우리까지 거리의 절반)</li>
     * </ul>
     * 검정 벽(밝기 ≈ 10) + 흰 바탕 → 80 근처, 회색 벽(≈ 122) + 흰 바탕 → 190 근처가 된다.
     */
    static int autoThreshold(int[] closed) {
        long total = closed.length;
        long[] hist = new long[256];
        for (int v : closed) hist[v]++;

        // 7칸 이동평균 (JPEG 잡음 완화)
        double[] sm = new double[256];
        for (int v = 0; v < 256; v++) {
            double s = 0;
            int n = 0;
            for (int k = -3; k <= 3; k++) {
                int u = v + k;
                if (u >= 0 && u < 256) { s += hist[u]; n++; }
            }
            sm[v] = s / n;
        }

        // 봉우리: 좌우 6칸 안에서 가장 높은 곳
        List<Integer> peaks = new ArrayList<>();
        for (int v = 0; v < 256; v++) {
            if (sm[v] <= 0) continue;
            boolean top = true;
            for (int k = -6; k <= 6; k++) {
                int u = v + k;
                if (k == 0 || u < 0 || u > 255) continue;
                if (sm[u] > sm[v] || (sm[u] == sm[v] && u < v)) { top = false; break; }
            }
            if (top) peaks.add(v);
        }
        int np = peaks.size();
        if (np == 0) return DEFAULT_THRESHOLD;

        // 봉우리마다 '질량' = 양옆 골짜기 사이의 픽셀 수
        int[] cut = new int[np];
        for (int i = 0; i < np; i++) {
            if (i == np - 1) { cut[i] = 255; continue; }
            int best = peaks.get(i);
            for (int v = peaks.get(i); v <= peaks.get(i + 1); v++) {
                if (sm[v] < sm[best]) best = v;
            }
            cut[i] = best;
        }
        long[] mass = new long[np];
        for (int i = 0; i < np; i++) {
            int from = (i == 0) ? 0 : cut[i - 1] + 1;
            for (int v = from; v <= cut[i]; v++) mass[i] += hist[v];
        }

        long minMass = Math.max(50, total / 700);   // 전체의 약 0.14%
        long maxMass = 0;
        for (int i = 0; i < np; i++) {
            if (isWallCandidate(peaks.get(i), mass[i], minMass, total)) maxMass = Math.max(maxMass, mass[i]);
        }
        if (maxMass == 0) return DEFAULT_THRESHOLD;

        int chosen = -1;
        for (int i = 0; i < np; i++) {
            if (isWallCandidate(peaks.get(i), mass[i], minMass, total) && mass[i] >= 0.08 * maxMass) {
                chosen = i;
                break;
            }
        }
        int c = peaks.get(chosen);

        // 벽 덩어리의 위쪽 끝: '비어 있지 않은' 밝기 칸이 이어지는 데까지 (10칸 이하 구멍은 건너뜀).
        // 얇은 벽의 안티앨리어싱 가장자리나 연한 벽처럼 벽 봉우리 바로 위에 붙은 둘째 봉우리도 벽 덩어리로 묶인다.
        double eps = Math.max(0.02 * sm[c], total * 6e-5);   // 벽 봉우리 높이의 2% (잡음 바닥 이상)
        int limit = Math.min(205, c + 100);
        int end = c;
        int hole = 0;
        for (int v = c + 1; v <= limit && hole <= 10; v++) {
            if (sm[v] >= eps) { end = v; hole = 0; } else hole++;
        }
        // 벽 덩어리(질량)보다 비슷하거나 무거운 다음 덩어리(색 칠·바탕·큰 가구)가 '다음 구조물'.
        // 얇은 벽의 안티앨리어싱 가장자리처럼 더 가벼운 부스러기는 벽의 일부로 보고 임계값을 그 위에 둔다.
        int from = (chosen == 0) ? 0 : cut[chosen - 1] + 1;
        long clusterMass = 0;
        for (int v = from; v <= end; v++) clusterMass += hist[v];
        int next = 255;
        for (int j = chosen + 1; j < np; j++) {
            if (peaks.get(j) > end + 10 && mass[j] >= minMass && mass[j] >= 0.8 * clusterMass) {
                next = peaks.get(j);
                break;
            }
        }
        // 벽 색과 다음 구조물의 한가운데(안티앨리어싱 가장자리를 반쯤 포함하는 자리)에 둔다
        int t = end + (int) Math.max(8, Math.min(127, (next - end) / 2.0));
        return Math.min(250, t);
    }

    private static boolean isWallCandidate(int center, long mass, long minMass, long total) {
        return center <= 205 && mass >= minMass && mass <= total * 0.35;
    }

    // ----------------------------------------------------------------------
    // 연결된 벽 덩어리만 남기기
    // ----------------------------------------------------------------------

    /**
     * 건물의 벽 네트워크만 남기고 글자·기둥·가구 같은 잔재를 버린다.
     * <ol>
     *   <li>서로 닿은 조각끼리 한 덩어리로 묶는다 (T·L 접합).</li>
     *   <li>가장 긴 덩어리를 본체로 삼고, 본체의 벽과 같은 직선 위에 있는(두께 비슷, 틈 ≤ 전체 크기의 30%) 덩어리를
     *       계속 붙여 간다 — 벽은 창·문 틈에서 끊기지만 한 건물의 벽이기 때문이다. 글자 획끼리 줄이 맞아도 본체와
     *       줄이 맞지 않으면 붙지 않는다.</li>
     *   <li>그래도 안 붙은 덩어리는 본체에 견줄 만한 크기(범위 12% 이상, 길이 10% 이상, 긴 벽 포함)일 때만 남긴다.</li>
     *   <li>남은 벽의 (길이 가중) 두께 90분위수를 기준으로, 그보다 너무 굵은 짧은 덩어리(기둥·가구·큰 글자)를 버린다.</li>
     * </ol>
     */
    private static List<PixelSegment> keepMainNetwork(List<PixelSegment> segs) {
        int n = segs.size();
        if (n <= 1) return segs;

        // 1) 닿은 조각끼리 연결 요소 (union-find)
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        double tol = 3.0;
        for (int i = 0; i < n; i++) {
            double[] ri = rect(segs.get(i), tol);
            for (int j = i + 1; j < n; j++) {
                double[] rj = rect(segs.get(j), tol);
                if (ri[0] <= rj[2] && rj[0] <= ri[2] && ri[1] <= rj[3] && rj[1] <= ri[3]) {
                    int a = find(parent, i), b = find(parent, j);
                    if (a != b) parent[a] = b;
                }
            }
        }
        int[] root = new int[n];
        double[] len = new double[n];
        double[] longest = new double[n];
        double[] minX = new double[n], minY = new double[n], maxX = new double[n], maxY = new double[n];
        Arrays.fill(minX, Double.MAX_VALUE);
        Arrays.fill(minY, Double.MAX_VALUE);
        Arrays.fill(maxX, -Double.MAX_VALUE);
        Arrays.fill(maxY, -Double.MAX_VALUE);
        double allMinX = Double.MAX_VALUE, allMinY = Double.MAX_VALUE, allMaxX = -Double.MAX_VALUE, allMaxY = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            int r = find(parent, i);
            root[i] = r;
            PixelSegment s = segs.get(i);
            len[r] += s.lengthPx();
            longest[r] = Math.max(longest[r], s.lengthPx());
            double x0 = Math.min(s.x1(), s.x2()), x1 = Math.max(s.x1(), s.x2());
            double y0 = Math.min(s.y1(), s.y2()), y1 = Math.max(s.y1(), s.y2());
            minX[r] = Math.min(minX[r], x0);
            maxX[r] = Math.max(maxX[r], x1);
            minY[r] = Math.min(minY[r], y0);
            maxY[r] = Math.max(maxY[r], y1);
            allMinX = Math.min(allMinX, x0);
            allMaxX = Math.max(allMaxX, x1);
            allMinY = Math.min(allMinY, y0);
            allMaxY = Math.max(allMaxY, y1);
        }
        int main = 0;
        for (int i = 0; i < n; i++) if (len[i] > len[main]) main = i;
        double gapLimit = 0.3 * Math.max(allMaxX - allMinX, allMaxY - allMinY);

        // 2) 본체와 같은 직선 위에 있는 덩어리를 계속 붙인다
        boolean[] keepComp = new boolean[n];
        keepComp[main] = true;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < n; i++) {
                if (keepComp[root[i]]) continue;
                for (int j = 0; j < n; j++) {
                    if (keepComp[root[j]] && continuesLine(segs.get(i), segs.get(j), gapLimit)) {
                        keepComp[root[i]] = true;
                        changed = true;
                        break;
                    }
                }
            }
        }

        // 3) 그래도 안 붙은 덩어리는 남긴 벽 전체에 견줄 만할 때만 남긴다
        double keptLen = 0, kMinX = Double.MAX_VALUE, kMinY = Double.MAX_VALUE, kMaxX = -Double.MAX_VALUE, kMaxY = -Double.MAX_VALUE;
        for (int r = 0; r < n; r++) {
            if (root[r] != r || !keepComp[r]) continue;
            keptLen += len[r];
            kMinX = Math.min(kMinX, minX[r]);
            kMaxX = Math.max(kMaxX, maxX[r]);
            kMinY = Math.min(kMinY, minY[r]);
            kMaxY = Math.max(kMaxY, maxY[r]);
        }
        double keptExtent = Math.max(kMaxX - kMinX, kMaxY - kMinY);
        for (int r = 0; r < n; r++) {
            if (root[r] != r || keepComp[r]) continue;
            double extent = Math.max(maxX[r] - minX[r], maxY[r] - minY[r]);
            // 긴 벽을 하나라도 품고 있어야 한다 (큰 글자는 획이 짧아 걸러진다)
            if (extent >= 0.12 * keptExtent && len[r] >= 0.1 * keptLen && longest[r] >= 0.12 * keptExtent) keepComp[r] = true;
        }

        // 4) 두께 기준: 남긴 벽 전체의 길이 가중 90분위수
        List<PixelSegment> keptSegs = new ArrayList<>();
        for (int i = 0; i < n; i++) if (keepComp[root[i]]) keptSegs.add(segs.get(i));
        double wallMax = weightedPercentileThickness(keptSegs, 0.9);
        double limit = Math.max(1.35 * wallMax, wallMax + 4);       // 이보다 굵은데 짧으면 기둥·가구·큰 글자 덩어리
        double hardLimit = Math.max(2.4 * wallMax, wallMax + 8);    // 이보다 굵으면 길이와 상관없이 벽이 아님

        List<PixelSegment> out = new ArrayList<>();
        for (PixelSegment s : keptSegs) {
            boolean blob = s.thickPx() > limit && s.lengthPx() < 4.0 * s.thickPx();
            if (!blob && s.thickPx() <= hardLimit) out.add(s);
        }
        return out;
    }

    /** a 가 b 와 같은 직선 위(축 차이 ≤ 4px 또는 두께의 절반)에 있고 두께가 비슷하며, 둘 사이 간격이 gapLimit 이하인가. */
    private static boolean continuesLine(PixelSegment a, PixelSegment b, double gapLimit) {
        if (a.horizontal() != b.horizontal()) return false;
        double axisA = a.horizontal() ? a.y1() : a.x1();
        double axisB = b.horizontal() ? b.y1() : b.x1();
        if (Math.abs(axisA - axisB) > Math.max(4.0, 0.5 * Math.max(a.thickPx(), b.thickPx()))) return false;
        double hi = Math.max(a.thickPx(), b.thickPx());
        double lo = Math.max(1e-6, Math.min(a.thickPx(), b.thickPx()));
        if (hi / lo > 1.5) return false;
        double a0 = a.horizontal() ? Math.min(a.x1(), a.x2()) : Math.min(a.y1(), a.y2());
        double a1 = a.horizontal() ? Math.max(a.x1(), a.x2()) : Math.max(a.y1(), a.y2());
        double b0 = b.horizontal() ? Math.min(b.x1(), b.x2()) : Math.min(b.y1(), b.y2());
        double b1 = b.horizontal() ? Math.max(b.x1(), b.x2()) : Math.max(b.y1(), b.y2());
        double gap = Math.max(0, Math.max(a0 - b1, b0 - a1));
        return gap <= gapLimit;
    }

    private static double[] rect(PixelSegment s, double tol) {
        double half = s.thickPx() / 2.0 + tol;
        double minX = Math.min(s.x1(), s.x2()), maxX = Math.max(s.x1(), s.x2());
        double minY = Math.min(s.y1(), s.y2()), maxY = Math.max(s.y1(), s.y2());
        return s.horizontal()
                ? new double[]{minX - tol, minY - half, maxX + tol, maxY + half}
                : new double[]{minX - half, minY - tol, maxX + half, maxY + tol};
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static double weightedPercentileThickness(List<PixelSegment> segs, double q) {
        if (segs.isEmpty()) return 8.0;
        List<PixelSegment> sorted = new ArrayList<>(segs);
        sorted.sort(Comparator.comparingDouble(PixelSegment::thickPx));
        double total = 0;
        for (PixelSegment s : sorted) total += s.lengthPx();
        double acc = 0;
        for (PixelSegment s : sorted) {
            acc += s.lengthPx();
            if (acc >= total * q) return s.thickPx();
        }
        return sorted.get(sorted.size() - 1).thickPx();
    }

    // ----------------------------------------------------------------------
    // 2단계: 픽셀 벽 → Plan (mm)
    // ----------------------------------------------------------------------

    /** 픽셀 단위로 추출된 벽 선분들을 실제 mm 단위의 Plan(벽만, 두께 통일)으로 변환한다. */
    public Plan toPlan(DetectionResult det, double mmPerNormPx, double wallThicknessMm, double wallHeightMm) {
        return toPlan(det, mmPerNormPx, wallThicknessMm, wallHeightMm, PlanOptions.wallsOnly());
    }

    /**
     * 벽 선분을 Plan 으로 바꾸면서 옵션에 따라
     * <ul>
     *   <li>measureThickness: 벽 두께를 이미지에서 잰 값(10mm 단위, 비슷한 값끼리 묶음)으로 쓴다. 못 쓰면 fallback 두께.</li>
     *   <li>detectOpenings: 같은 직선 위에서 벽이 끊어진 자리(0.5~3.2m)를 한 벽으로 이어 붙이고 문/창문을 배치한다.</li>
     *   <li>detectRooms: 벽으로 완전히 닫힌 공간을 방(벽 중심선 기준 꼭짓점)으로 만든다.
     *       문/창문을 만들지 않더라도 끊긴 벽은 이어 붙여(개구부 없는 통벽) 방이 닫히게 한다.</li>
     * </ul>
     */
    public Plan toPlan(DetectionResult det, double mmPerNormPx, double fallbackThicknessMm,
                       double wallHeightMm, PlanOptions opt) {
        double mm = mmPerNormPx;
        List<Line> lines = new ArrayList<>();
        for (PixelSegment s : det.segments()) lines.add(Line.of(s));

        // 방은 벽이 완전히 닫혀야 만들어지므로, 문/창문을 안 만들더라도 방을 만들 땐 끊긴 자리를 벽으로 이어 붙인다.
        if (opt.detectOpenings() || opt.detectRooms()) {
            lines = FloorplanOpenings.bridge(lines, Math.max(14.0, OPENING_MIN_MM / mm), OPENING_MAX_MM / mm);
        }

        double[] thickMm = new double[lines.size()];
        if (opt.measureThickness()) {
            measureThickness(lines, mm, thickMm, fallbackThicknessMm);
        } else {
            Arrays.fill(thickMm, fallbackThicknessMm);
        }

        Plan plan = new Plan();
        Map<Line, Wall> wallOf = new IdentityHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            double x1 = snap10(l.x(l.a) * mm), y1 = snap10(l.y(l.a) * mm);
            double x2 = snap10(l.x(l.b) * mm), y2 = snap10(l.y(l.b) * mm);
            if (Math.hypot(x2 - x1, y2 - y1) >= 100.0) {
                Wall wall = new Wall(new Point2D(x1, y1), new Point2D(x2, y2), thickMm[i], wallHeightMm);
                plan.addWall(wall);
                wallOf.put(l, wall);
            }
        }

        if (opt.detectOpenings()) {
            FloorplanOpenings.Ink ink = new FloorplanOpenings.Ink(det.normalizedImage());
            for (Line l : lines) {
                Wall wall = wallOf.get(l);
                if (wall == null) continue;
                for (double[] gap : l.gaps) {
                    Opening o = makeOpening(ink, l, wall, gap, mm, wallHeightMm);
                    if (o != null) plan.addOpening(o);
                }
            }
        }

        if (opt.detectRooms()) {
            List<double[][]> polygons = FloorplanRooms.detect(lines, MIN_ROOM_AREA_M2 * 1_000_000.0 / (mm * mm));
            int n = 1;
            for (double[][] poly : polygons) {
                List<Point2D> corners = new ArrayList<>();
                for (double[] p : poly) corners.add(new Point2D(snap10(p[0] * mm), snap10(p[1] * mm)));
                plan.addRoom(new Room("방 " + n, ROOM_PALETTE[(n - 1) % ROOM_PALETTE.length], corners));
                n++;
            }
        }
        return plan;
    }

    private static Opening makeOpening(FloorplanOpenings.Ink ink, Line l, Wall wall, double[] gap,
                                       double mm, double wallHeightMm) {
        Opening.Type type = FloorplanOpenings.classify(ink, l, gap[0], gap[1], mm);
        double len = wall.length();
        double width = Math.max(400, Math.min(3200, snap10((gap[1] - gap[0]) * mm)));
        double offset = snap10((gap[0] - l.a) * mm);
        if (offset < 0) offset = 0;
        if (offset + width > len) {
            width = Math.min(width, len - offset);
            if (width < 300) {                       // 벽 끝에 너무 바짝 붙었으면 안쪽으로 당긴다
                width = Math.min(Math.max(400, snap10((gap[1] - gap[0]) * mm)), len);
                offset = Math.max(0, len - width);
            }
        }
        if (width < 300) return null;
        boolean door = type == Opening.Type.DOOR;
        double sill = door ? 0 : 900;
        double height = door ? 2100 : 1200;
        if (sill + height > wallHeightMm) height = Math.max(300, wallHeightMm - sill);
        return new Opening(type, wall, offset, width, sill, height);
    }

    /**
     * 벽 두께(mm)를 잰다: px × mm/px 를 10mm 단위로 어림하고, 20~25% 이내로 비슷한 값끼리 묶어
     * 묶음 안에서는 (길이 가중) 중앙값 하나로 통일한다. 외벽·내벽처럼 두께가 두 종류면 두 값이 나온다.
     */
    private static void measureThickness(List<Line> lines, double mm, double[] out, double fallbackMm) {
        int n = lines.size();
        if (n == 0) return;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingDouble(i -> lines.get(i).thick));

        int start = 0;
        while (start < n) {
            double base = lines.get(order[start]).thick * mm;
            int end = start;
            while (end + 1 < n && lines.get(order[end + 1]).thick * mm <= base * 1.25 + 10) end++;

            double total = 0;
            for (int k = start; k <= end; k++) total += lines.get(order[k]).length();
            double acc = 0, median = lines.get(order[end]).thick * mm;
            for (int k = start; k <= end; k++) {
                acc += lines.get(order[k]).length();
                if (acc >= total / 2) { median = lines.get(order[k]).thick * mm; break; }
            }
            double value = Math.max(60, Math.min(600, snap10(median)));
            if (!(value > 0)) value = fallbackMm;
            for (int k = start; k <= end; k++) out[order[k]] = value;
            start = end + 1;
        }
    }

    private static double snap10(double v) {
        return Math.round(v / 10.0) * 10.0;
    }

    // ----------------------------------------------------------------------
    // 수평 / 수직 벽 밴드 추출
    // ----------------------------------------------------------------------

    private static class Band {
        double x1, x2;
        int yStart, yEnd;

        Band(double x1, double x2, int y) {
            this.x1 = x1;
            this.x2 = x2;
            this.yStart = y;
            this.yEnd = y;
        }

        double width() { return x2 - x1; }
        int thick() { return yEnd - yStart + 1; }
    }

    private static List<PixelSegment> extractHorizontalWalls(boolean[][] mask, int w, int h,
                                                             int minLenPx, int maxThickPx) {
        List<Band> active = new ArrayList<>();
        List<Band> finished = new ArrayList<>();

        for (int y = 0; y < h; y++) {
            List<double[]> runs = new ArrayList<>();
            int x = 0;
            while (x < w) {
                if (!mask[y][x]) { x++; continue; }
                int x0 = x;
                while (x < w && mask[y][x]) x++;
                int x1 = x - 1;
                if (x1 - x0 + 1 >= minLenPx) {
                    runs.add(new double[]{x0, x1});
                }
            }

            List<Band> nextActive = new ArrayList<>();
            boolean[] runUsed = new boolean[runs.size()];

            for (Band b : active) {
                int bestIdx = -1;
                double bestOverlap = 0;
                for (int i = 0; i < runs.size(); i++) {
                    if (runUsed[i]) continue;
                    double rx1 = runs.get(i)[0], rx2 = runs.get(i)[1];
                    double ov = Math.min(b.x2, rx2) - Math.max(b.x1, rx1);
                    if (ov >= Math.min(b.width(), rx2 - rx1) * 0.72
                            && Math.abs(b.x1 - rx1) <= 14 && Math.abs(b.x2 - rx2) <= 14) {
                        if (ov > bestOverlap) {
                            bestOverlap = ov;
                            bestIdx = i;
                        }
                    }
                }
                if (bestIdx >= 0) {
                    runUsed[bestIdx] = true;
                    double rx1 = runs.get(bestIdx)[0], rx2 = runs.get(bestIdx)[1];
                    b.x1 = Math.min(b.x1, rx1);
                    b.x2 = Math.max(b.x2, rx2);
                    b.yEnd = y;
                    nextActive.add(b);
                } else {
                    finished.add(b);
                }
            }

            for (int i = 0; i < runs.size(); i++) {
                if (!runUsed[i]) {
                    nextActive.add(new Band(runs.get(i)[0], runs.get(i)[1], y));
                }
            }
            active = nextActive;
        }
        finished.addAll(active);

        List<PixelSegment> out = new ArrayList<>();
        for (Band b : finished) {
            int th = b.thick();
            if (th >= 3 && th <= maxThickPx && b.width() >= minLenPx) {
                double cy = (b.yStart + b.yEnd) * 0.5;
                out.add(new PixelSegment(b.x1, cy, b.x2, cy, th, true));
            }
        }
        return out;
    }

    private static List<PixelSegment> extractVerticalWalls(boolean[][] mask, int w, int h,
                                                           int minLenPx, int maxThickPx) {
        List<Band> active = new ArrayList<>();
        List<Band> finished = new ArrayList<>();

        for (int x = 0; x < w; x++) {
            List<double[]> runs = new ArrayList<>();
            int y = 0;
            while (y < h) {
                if (!mask[y][x]) { y++; continue; }
                int y0 = y;
                while (y < h && mask[y][x]) y++;
                int y1 = y - 1;
                if (y1 - y0 + 1 >= minLenPx) {
                    runs.add(new double[]{y0, y1});
                }
            }

            List<Band> nextActive = new ArrayList<>();
            boolean[] runUsed = new boolean[runs.size()];

            for (Band b : active) {
                int bestIdx = -1;
                double bestOverlap = 0;
                for (int i = 0; i < runs.size(); i++) {
                    if (runUsed[i]) continue;
                    double ry1 = runs.get(i)[0], ry2 = runs.get(i)[1];
                    double ov = Math.min(b.x2, ry2) - Math.max(b.x1, ry1);
                    if (ov >= Math.min(b.width(), ry2 - ry1) * 0.72
                            && Math.abs(b.x1 - ry1) <= 14 && Math.abs(b.x2 - ry2) <= 14) {
                        if (ov > bestOverlap) {
                            bestOverlap = ov;
                            bestIdx = i;
                        }
                    }
                }
                if (bestIdx >= 0) {
                    runUsed[bestIdx] = true;
                    double ry1 = runs.get(bestIdx)[0], ry2 = runs.get(bestIdx)[1];
                    b.x1 = Math.min(b.x1, ry1);
                    b.x2 = Math.max(b.x2, ry2);
                    b.yEnd = x;
                    nextActive.add(b);
                } else {
                    finished.add(b);
                }
            }

            for (int i = 0; i < runs.size(); i++) {
                if (!runUsed[i]) {
                    nextActive.add(new Band(runs.get(i)[0], runs.get(i)[1], x));
                }
            }
            active = nextActive;
        }
        finished.addAll(active);

        List<PixelSegment> out = new ArrayList<>();
        for (Band b : finished) {
            int th = b.thick();
            if (th >= 3 && th <= maxThickPx && b.width() >= minLenPx) {
                double cx = (b.yStart + b.yEnd) * 0.5;
                out.add(new PixelSegment(cx, b.x1, cx, b.x2, th, false));
            }
        }
        return out;
    }

    // ----------------------------------------------------------------------
    // 동일선 병합 및 교차점 스냅
    // ----------------------------------------------------------------------

    private static List<PixelSegment> mergeCollinear(List<PixelSegment> segs, boolean horizontal,
                                                     double axisTol, double gapTol) {
        if (segs.isEmpty()) return segs;
        List<PixelSegment> sorted = new ArrayList<>(segs);
        sorted.sort(Comparator.comparingDouble(s -> horizontal ? s.y1() : s.x1()));

        List<PixelSegment> out = new ArrayList<>();
        boolean[] used = new boolean[sorted.size()];

        for (int i = 0; i < sorted.size(); i++) {
            if (used[i]) continue;
            PixelSegment cur = sorted.get(i);
            used[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = 0; j < sorted.size(); j++) {
                    if (used[j]) continue;
                    PixelSegment cand = sorted.get(j);
                    double axisDiff = horizontal ? Math.abs(cur.y1() - cand.y1()) : Math.abs(cur.x1() - cand.x1());
                    if (axisDiff > axisTol) continue;

                    double a0 = horizontal ? cur.x1() : cur.y1();
                    double a1 = horizontal ? cur.x2() : cur.y2();
                    double b0 = horizontal ? cand.x1() : cand.y1();
                    double b1 = horizontal ? cand.x2() : cand.y2();

                    if (b0 <= a1 + gapTol && a0 <= b1 + gapTol) {
                        double m0 = Math.min(a0, b0);
                        double m1 = Math.max(a1, b1);
                        double avgAxis = ((horizontal ? cur.y1() : cur.x1()) * cur.lengthPx()
                                + (horizontal ? cand.y1() : cand.x1()) * cand.lengthPx())
                                / Math.max(1.0, cur.lengthPx() + cand.lengthPx());
                        double avgThick = 0.5 * (cur.thickPx() + cand.thickPx());
                        cur = horizontal
                                ? new PixelSegment(m0, avgAxis, m1, avgAxis, avgThick, true)
                                : new PixelSegment(avgAxis, m0, avgAxis, m1, avgThick, false);
                        used[j] = true;
                        changed = true;
                    }
                }
            }
            out.add(cur);
        }
        return out;
    }

    private static List<PixelSegment> snapIntersections(List<PixelSegment> segs, double snapTol) {
        List<PixelSegment> hList = new ArrayList<>();
        List<PixelSegment> vList = new ArrayList<>();
        for (PixelSegment s : segs) {
            if (s.horizontal()) hList.add(s);
            else vList.add(s);
        }

        // 수평 벽 끝점 <-> 수직 벽 선분 스냅
        List<PixelSegment> snappedH = new ArrayList<>();
        for (PixelSegment h : hList) {
            double x1 = h.x1(), x2 = h.x2(), y = h.y1();
            for (PixelSegment v : vList) {
                if (y >= v.y1() - snapTol && y <= v.y2() + snapTol) {
                    double tol = Math.min(snapTol, v.thickPx() / 2 + 3);   // 끝이 직각 벽의 두께 안쪽일 때만 (창 틈 옆 끝은 건드리지 않음)
                    if (Math.abs(x1 - v.x1()) <= tol) x1 = v.x1();
                    if (Math.abs(x2 - v.x1()) <= tol) x2 = v.x1();
                }
            }
            snappedH.add(new PixelSegment(Math.min(x1, x2), y, Math.max(x1, x2), y, h.thickPx(), true));
        }

        // 수직 벽 끝점 <-> 수평 벽 선분 스냅
        List<PixelSegment> snappedV = new ArrayList<>();
        for (PixelSegment v : vList) {
            double y1 = v.y1(), y2 = v.y2(), x = v.x1();
            for (PixelSegment h : snappedH) {
                if (x >= h.x1() - snapTol && x <= h.x2() + snapTol) {
                    double tol = Math.min(snapTol, h.thickPx() / 2 + 3);
                    if (Math.abs(y1 - h.y1()) <= tol) y1 = h.y1();
                    if (Math.abs(y2 - h.y1()) <= tol) y2 = h.y1();
                }
            }
            snappedV.add(new PixelSegment(x, Math.min(y1, y2), x, Math.max(y1, y2), v.thickPx(), false));
        }

        List<PixelSegment> out = new ArrayList<>(snappedH.size() + snappedV.size());
        out.addAll(snappedH);
        out.addAll(snappedV);
        return out;
    }
}
