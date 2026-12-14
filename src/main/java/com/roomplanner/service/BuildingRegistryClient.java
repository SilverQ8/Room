package com.roomplanner.service;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 공공데이터포털 "건축HUB 건축물대장정보 서비스"(BldRgstHubService) 클라이언트.
 * 지번(법정동코드 + 본번 + 부번)으로 건물의 표제부(건축면적·연면적·층수)와 층별 면적을 조회한다.
 *
 * <p>인증키는 코드에 넣지 않는다. 환경변수 {@value #KEY_ENV} 를 먼저 보고, 없으면
 * {@code config/api_keys.properties} (Git 제외)를 본다. 키는 오류 메시지에도 찍지 않는다.</p>
 */
public class BuildingRegistryClient {

    public static final String KEY_ENV = "DATA_GO_KR_KEY";
    public static final Path KEY_FILE = Paths.get("config", "api_keys.properties");
    private static final String KEY_PROP = "data_go_kr.key";
    static final String BASE = "https://apis.data.go.kr/1613000/BldRgstHubService/";
    private static final int PAGE_ROWS = 100;
    private static final int MAX_PAGES = 5;

    /** 지번 한 필지. */
    public record Lot(String sigunguCd, String bjdongCd, String platGbCd, String bun, String ji) {
        /**
         * @param legalDongCode 법정동코드 10자리 (예: 1114010300 = 서울특별시 중구 태평로1가). 하이픈·공백은 무시.
         * @param main 본번 (예: 31), @param sub 부번 (예: 2, 없으면 빈칸), @param mountain 산 번지이면 true
         */
        public static Lot of(String legalDongCode, String main, String sub, boolean mountain) {
            String code = legalDongCode == null ? "" : legalDongCode.replaceAll("[\\s-]", "");
            if (!code.matches("\\d{10}")) {
                throw new IllegalArgumentException("법정동코드는 숫자 10자리입니다 (예: 1114010300)");
            }
            return new Lot(code.substring(0, 5), code.substring(5), mountain ? "1" : "0", pad4(main, "본번", true), pad4(sub, "부번", false));
        }

        private static String pad4(String v, String name, boolean required) {
            String s = v == null ? "" : v.trim();
            if (s.isEmpty()) {
                if (required) throw new IllegalArgumentException(name + "을(를) 입력해 주세요");
                return "0000";
            }
            if (!s.matches("\\d{1,4}")) throw new IllegalArgumentException(name + "은(는) 숫자 1~4자리입니다");
            return "0".repeat(4 - s.length()) + s;
        }

        public String describe() {
            int b = Integer.parseInt(bun), j = Integer.parseInt(ji);
            return sigunguCd + bjdongCd + " " + (platGbCd.equals("1") ? "산 " : "") + b + (j > 0 ? "-" + j : "");
        }
    }

    /** 표제부 한 동. 면적은 ㎡. */
    public record Building(String registryPk, String lotAddress, String roadAddress, String dongName, String buildingName,
                           String kind, String mainPurpose, double archAreaM2, double totAreaM2,
                           int groundFloors, int undergroundFloors, String approvalDate) {
        /** 목록에 보여 줄 이름. 건물명이 없으면(단독주택 등) 주소로 대신한다. */
        public String displayName() {
            if (!buildingName.isEmpty()) return buildingName + (dongName.isEmpty() ? "" : " " + dongName);
            if (!dongName.isEmpty()) return dongName;
            return roadAddress.isEmpty() ? lotAddress : roadAddress;
        }
    }

    /** 한 층의 면적. 층별개요는 한 층을 용도별로 나눠 주므로 같은 층의 행을 합산한 값이다. */
    public record FloorArea(String zone, int floorNo, String label, double areaM2, int useCount) {}

    public static class ApiException extends Exception {
        public ApiException(String message) { super(message); }

        public ApiException(String message, Throwable cause) { super(message, cause); }
    }

    /** 실제 통신 부분. 시험에서는 미리 만든 응답을 돌려주는 것으로 바꿔 끼운다. */
    @FunctionalInterface
    public interface Transport {
        String get(String url) throws IOException, InterruptedException;
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final String key;
    private final Transport transport;

    public BuildingRegistryClient(String key) {
        this(key, BuildingRegistryClient::httpGet);
    }

    public BuildingRegistryClient(String key, Transport transport) {
        this.key = key == null ? "" : key;
        this.transport = transport;
    }

    private static String httpGet(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/xml")
                .GET().build();
        HttpResponse<byte[]> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
        return new String(resp.body(), StandardCharsets.UTF_8);   // 인증 오류도 XML 본문으로 오므로 상태 코드와 무관하게 해석한다
    }

    // ------------------------------------------------------------------
    // 인증키
    // ------------------------------------------------------------------

    /** 환경변수 → 설정 파일 순으로 인증키를 찾는다. 없으면 null. */
    public static String findKey() {
        String env = System.getenv(KEY_ENV);
        if (env != null && !env.isBlank()) return normalizeKey(env);
        String fromFile = readKeyFile();
        return fromFile == null ? null : normalizeKey(fromFile);
    }

    /** 사용자에게 보여 줄 "키를 어디서 읽었는지". 키 자체는 절대 돌려주지 않는다. */
    public static String keySource() {
        String env = System.getenv(KEY_ENV);
        if (env != null && !env.isBlank()) return "환경변수 " + KEY_ENV;
        if (readKeyFile() != null) return KEY_FILE.toString().replace('\\', '/');
        return null;
    }

    public static void saveKey(String key) throws IOException {
        if (KEY_FILE.getParent() != null) Files.createDirectories(KEY_FILE.getParent());
        Properties p = new Properties();
        p.setProperty(KEY_PROP, key.trim());
        try (OutputStream out = Files.newOutputStream(KEY_FILE);
             OutputStreamWriter w = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            p.store(w, "공공데이터포털 인증키 - 비밀번호처럼 다루세요. 이 파일을 Git에 올리거나 남에게 보내지 마세요.");
        }
    }

    private static String readKeyFile() {
        try {
            if (!Files.isRegularFile(KEY_FILE)) return null;
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(KEY_FILE);
                 InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                p.load(r);
            }
            String v = p.getProperty(KEY_PROP);
            return (v == null || v.isBlank()) ? null : v;
        } catch (IOException e) {
            return null;
        }
    }

    /** 포털의 "Encoding 키"(% 포함)를 붙여 넣어도 동작하도록 한 번 풀어 둔다. 요청할 때 다시 한 번만 인코딩한다. */
    public static String normalizeKey(String raw) {
        String k = raw.trim();
        if (k.contains("%")) {
            try { k = URLDecoder.decode(k, StandardCharsets.UTF_8); } catch (IllegalArgumentException ignored) { }
        }
        return k;
    }

    // ------------------------------------------------------------------
    // 조회
    // ------------------------------------------------------------------

    /** 표제부: 그 필지에 있는 건물(동) 목록. */
    public List<Building> findBuildings(Lot lot) throws ApiException {
        List<Map<String, String>> rows = fetchAll("getBrTitleInfo", lot);
        List<Building> list = new ArrayList<>();
        for (Map<String, String> r : rows) list.add(toBuilding(r));
        return list;
    }

    /** 층별개요: 선택한 건물(registryPk)의 층별 면적. registryPk가 비면 필지의 모든 건물을 합쳐 본다. */
    public List<FloorArea> findFloorAreas(Lot lot, String registryPk) throws ApiException {
        return aggregateFloors(fetchAll("getBrFlrOulnInfo", lot), registryPk);
    }

    private List<Map<String, String>> fetchAll(String operation, Lot lot) throws ApiException {
        if (key.isEmpty()) throw new ApiException("인증키가 없습니다. 환경변수 " + KEY_ENV + " 를 설정하거나 키를 입력해 주세요.");
        List<Map<String, String>> all = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            Page p = parsePage(requestPage(operation, lot, page));
            all.addAll(p.items());
            if (p.items().isEmpty() || all.size() >= p.totalCount()) break;
        }
        return all;
    }

    private String requestPage(String operation, Lot lot, int page) throws ApiException {
        String url = BASE + operation
                + "?serviceKey=" + URLEncoder.encode(key, StandardCharsets.UTF_8)
                + "&sigunguCd=" + lot.sigunguCd() + "&bjdongCd=" + lot.bjdongCd()
                + "&platGbCd=" + lot.platGbCd() + "&bun=" + lot.bun() + "&ji=" + lot.ji()
                + "&numOfRows=" + PAGE_ROWS + "&pageNo=" + page;
        try {
            return transport.get(url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException("조회가 중단되었습니다.");
        } catch (IOException e) {
            throw new ApiException("서버에 연결하지 못했습니다. 인터넷 연결을 확인해 주세요. (" + mask(e.getClass().getSimpleName() + ": " + e.getMessage()) + ")", e);
        }
    }

    /** 키가 오류 메시지·로그에 섞여 나가지 않도록 가린다. */
    private String mask(String s) {
        if (s == null) return "";
        String m = s;
        if (!key.isEmpty()) {
            m = m.replace(key, "***");
            m = m.replace(URLEncoder.encode(key, StandardCharsets.UTF_8), "***");
        }
        return m;
    }

    // ------------------------------------------------------------------
    // 응답 해석 (XML)
    // ------------------------------------------------------------------

    record Page(List<Map<String, String>> items, int totalCount) {}

    static Page parsePage(String xml) throws ApiException {
        Element root;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);   // 외부 엔티티 공격 차단
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            var builder = f.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());   // 오류를 콘솔에 찍지 않고 예외로만 알린다
            root = builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (Exception e) {
            throw new ApiException("서버 응답을 해석하지 못했습니다. 잠시 뒤 다시 시도해 주세요.", e);
        }

        if ("OpenAPI_ServiceResponse".equals(root.getTagName())) {   // 인증키·권한·한도 오류
            throw new ApiException(friendlyAuthError(text(root, "errMsg"), text(root, "returnAuthMsg"), text(root, "returnReasonCode")));
        }
        if (!"response".equals(root.getTagName())) {   // 형식은 XML이지만 이 서비스의 응답이 아니다 (오류 안내 HTML 등)
            throw new ApiException("서버 응답을 해석하지 못했습니다. 잠시 뒤 다시 시도해 주세요.");
        }
        String code = text(root, "resultCode");
        if (!code.isEmpty() && !"00".equals(code)) {
            throw new ApiException("서비스 오류(" + code + "): " + text(root, "resultMsg"));
        }

        List<Map<String, String>> items = new ArrayList<>();
        NodeList nodes = root.getElementsByTagName("item");
        for (int i = 0; i < nodes.getLength(); i++) {
            Map<String, String> row = new LinkedHashMap<>();
            NodeList kids = nodes.item(i).getChildNodes();
            for (int j = 0; j < kids.getLength(); j++) {
                Node kid = kids.item(j);
                if (kid.getNodeType() == Node.ELEMENT_NODE) row.put(kid.getNodeName(), kid.getTextContent().trim());   // " " 한 칸짜리 빈 값 정리
            }
            items.add(row);
        }
        return new Page(items, (int) num(text(root, "totalCount")));
    }

    private static String text(Element root, String tag) {
        NodeList list = root.getElementsByTagName(tag);
        return list.getLength() == 0 ? "" : list.item(0).getTextContent().trim();
    }

    static String friendlyAuthError(String errMsg, String authMsg, String reasonCode) {
        String e = errMsg == null ? "" : errMsg.toUpperCase();
        if (e.contains("NOT_REGISTERED")) {
            return "인증키가 등록되어 있지 않습니다. 키가 맞는지 확인하세요. 활용신청 승인 직후라면 반영까지 1~2시간 걸릴 수 있습니다.";
        }
        if (e.contains("ACCESS DENIED") || "20".equals(reasonCode)) {
            return "이 인증키는 '건축HUB 건축물대장정보 서비스' 사용이 승인되지 않았습니다. 공공데이터포털의 활용신청 상태를 확인하세요.";
        }
        if (e.contains("LIMITED_NUMBER") || "22".equals(reasonCode)) {
            return "오늘 사용할 수 있는 호출 한도를 넘었습니다. 내일 다시 시도하세요.";
        }
        if (e.contains("INVALID_REQUEST_PARAMETER") || "10".equals(reasonCode)) {
            return "요청 값이 올바르지 않습니다. 법정동코드, 본번, 부번을 확인하세요.";
        }
        if (e.contains("EXPIRED") || "31".equals(reasonCode)) {
            return "인증키 사용 기간이 끝났습니다. 공공데이터포털에서 연장하세요.";
        }
        return "공공데이터포털 오류: " + (errMsg == null || errMsg.isEmpty() ? "알 수 없음" : errMsg)
                + (authMsg == null || authMsg.isEmpty() ? "" : " (" + authMsg + ")");
    }

    // ------------------------------------------------------------------
    // 행 → 값
    // ------------------------------------------------------------------

    static Building toBuilding(Map<String, String> r) {
        return new Building(
                r.getOrDefault("mgmBldrgstPk", ""),
                r.getOrDefault("platPlc", ""),
                r.getOrDefault("newPlatPlc", ""),
                r.getOrDefault("dongNm", ""),
                r.getOrDefault("bldNm", ""),
                r.getOrDefault("mainAtchGbCdNm", ""),
                r.getOrDefault("mainPurpsCdNm", ""),
                num(r.get("archArea")),
                num(r.get("totArea")),
                (int) num(r.get("grndFlrCnt")),
                (int) num(r.get("ugrndFlrCnt")),
                r.getOrDefault("useAprDay", ""));
    }

    static List<FloorArea> aggregateFloors(List<Map<String, String>> rows, String registryPk) {
        record Acc(String zoneCd, String zone, int no, String name, double[] sum, int[] uses) {}
        Map<String, Acc> byFloor = new LinkedHashMap<>();
        for (Map<String, String> r : rows) {
            String pk = r.getOrDefault("mgmBldrgstPk", "");
            if (registryPk != null && !registryPk.isBlank() && !pk.isBlank() && !pk.equals(registryPk)) continue;   // 다른 동은 제외
            String zoneCd = r.getOrDefault("flrGbCd", "");
            int no = (int) num(r.get("flrNo"));
            Acc a = byFloor.computeIfAbsent(zoneCd + "|" + no + "|" + pk,
                    k -> new Acc(zoneCd, r.getOrDefault("flrGbCdNm", ""), no, r.getOrDefault("flrNoNm", ""), new double[1], new int[1]));
            a.sum()[0] += num(r.get("area"));
            a.uses()[0]++;
        }
        List<Acc> accs = new ArrayList<>(byFloor.values());
        // 지하(깊은 층부터) → 지상(낮은 층부터) → 옥탑
        accs.sort(Comparator.comparingInt((Acc a) -> zoneRank(a.zoneCd()))
                .thenComparingInt(a -> zoneRank(a.zoneCd()) == 0 ? -a.no() : a.no()));
        List<FloorArea> out = new ArrayList<>();
        for (Acc a : accs) {
            String label = a.name().isEmpty() ? a.zone() + " " + a.no() + "층"
                    : (a.zone().isEmpty() || a.zone().equals("지상") || a.name().contains(a.zone().substring(0, 1))) ? a.name() : a.zone() + " " + a.name();
            out.add(new FloorArea(a.zone(), a.no(), label, a.sum()[0], a.uses()[0]));
        }
        return out;
    }

    private static int zoneRank(String zoneCd) {
        return switch (zoneCd) { case "10" -> 0; case "20" -> 1; case "30" -> 2; default -> 3; };
    }

    static double num(String s) {
        if (s == null || s.isBlank()) return 0;
        try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
