package tw.gatepass.support;

import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 測試用 HTTP 用戶端：自己保存 Cookie，並在寫入請求帶上 CSRF 權杖，行為與前端相同。
 * 每個實例代表一個瀏覽器（一位使用者）。
 */
public class Api {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Resp(int status, byte[] raw, String contentType, HttpResponse<byte[]> http) {

        public String text() {
            return new String(raw, StandardCharsets.UTF_8);
        }

        public JsonNode json() {
            return JSON.readTree(raw);
        }

        public String message() {
            return json().path("message").asString("");
        }

        public String code() {
            return json().path("code").asString("");
        }
    }

    public record Part(String filename, String contentType, byte[] data) {}

    /** 查詢參數值的 URL 編碼（中文關鍵字等）。 */
    public static String enc(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private final String base;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http;
    private boolean sendCsrf = true;

    public Api(int port) {
        this.base = "http://localhost:" + port;
        this.http = HttpClient.newBuilder().cookieHandler(cookies).build();
        get("/api/auth/session");
    }

    /** 模擬不帶 CSRF 權杖的請求（例如來自其他網站的偽造請求）。 */
    public Api withoutCsrf() {
        this.sendCsrf = false;
        return this;
    }

    private String csrf() {
        return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(HttpCookie::getValue).findFirst().orElse("");
    }

    public String cookie(String name) {
        return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name))
                .map(HttpCookie::getValue).findFirst().orElse(null);
    }

    private Resp send(HttpRequest.Builder b) {
        try {
            HttpResponse<byte[]> r = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Resp(r.statusCode(), r.body(), r.headers().firstValue("content-type").orElse(""), r);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpRequest.Builder req(String path) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (sendCsrf) {
            b.header("X-XSRF-TOKEN", csrf());
        }
        return b;
    }

    public Resp get(String path) {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET());
    }

    public Resp post(String path, Object body) {
        return send(req(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
    }

    public Resp put(String path, Object body) {
        return send(req(path).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
    }

    public Resp delete(String path) {
        return send(req(path).DELETE());
    }

    /** multipart/form-data：data 為 JSON，files 為附件（紙本補登）。 */
    public Resp multipart(String method, String path, Object data, List<Part> files) {
        String boundary = "----gatepass" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"data\"; filename=\"data.json\"\r\n"
                    + "Content-Type: application/json\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(JSON.writeValueAsBytes(data));
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            for (Part p : files) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\""
                        + p.filename() + "\"\r\nContent-Type: " + p.contentType() + "\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.write(p.data());
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return send(req(path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())));
    }
}
