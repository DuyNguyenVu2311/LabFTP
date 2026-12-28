package doanmonhoc.db;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Gọi Supabase PostgREST API bằng java.net.http.HttpClient của JDK 22 (0 thư viện ngoài).
 */
public final class SupabaseHttpClient {
    /** Supabase có trả lời và nói yêu cầu sai (trùng tên, dữ liệu không hợp lệ). Khác với mất mạng, gửi lại cũng không được. */
    public static final class RejectedException extends IOException {
        public RejectedException(String message) {
            super(message);
        }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final String baseRestUrl;
    private final String apiKey;
    private final HttpClient http;

    public SupabaseHttpClient(String supabaseUrl, String apiKey) {
        String clean = supabaseUrl.endsWith("/") ? supabaseUrl.substring(0, supabaseUrl.length() - 1) : supabaseUrl;
        this.baseRestUrl = clean + "/rest/v1";
        this.apiKey = apiKey;
        this.http = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .build();
    }

    public String get(String pathAndQuery) throws IOException {
        HttpRequest req = baseBuilder(pathAndQuery).GET().build();
        return send(req);
    }

    public String post(String pathAndQuery, String jsonBody, String preferHeader) throws IOException {
        HttpRequest.Builder b = baseBuilder(pathAndQuery)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (preferHeader != null && !preferHeader.isEmpty()) {
            b.header("Prefer", preferHeader);
        }
        return send(b.build());
    }

    public String patch(String pathAndQuery, String jsonBody) throws IOException {
        HttpRequest req = baseBuilder(pathAndQuery)
                .header("Content-Type", "application/json")
                .header("Prefer", "return=minimal")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return send(req);
    }

    public String delete(String pathAndQuery) throws IOException {
        HttpRequest req = baseBuilder(pathAndQuery)
                .header("Prefer", "return=minimal")
                .DELETE()
                .build();
        return send(req);
    }

    public static String encodeParam(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private HttpRequest.Builder baseBuilder(String pathAndQuery) {
        String suffix = pathAndQuery.startsWith("/") ? pathAndQuery : "/" + pathAndQuery;
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(baseRestUrl + suffix))
                .timeout(TIMEOUT)
                .header("apikey", apiKey)
                .header("Accept", "application/json");
        // Khóa mới sb_secret_ / sb_publishable_ chỉ gửi qua header apikey (không gửi Bearer JWT)
        if (!apiKey.startsWith("sb_secret_") && !apiKey.startsWith("sb_publishable_")) {
            b.header("Authorization", "Bearer " + apiKey);
        }
        return b;
    }

    private String send(HttpRequest req) throws IOException {
        try {
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = res.statusCode();
            if (code < 200 || code >= 300) {
                String message = "Supabase HTTP " + code + ": " + res.body();
                throw code == 400 || code == 409 || code == 422 ? new RejectedException(message) : new IOException(message);
            }
            return res.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Yêu cầu Supabase bị ngắt", e);
        }
    }
}
