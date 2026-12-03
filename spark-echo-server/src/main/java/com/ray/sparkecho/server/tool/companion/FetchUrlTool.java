package com.ray.sparkecho.server.tool.companion;

import com.fasterxml.jackson.databind.JsonNode;
import com.ray.sparkecho.agent.tool.AgentTool;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 前台只读工具 4：抓取网页纯文本正文（用于补全划词 source_url 上下文或精读搜索结果链接）。
 * 内置三道安全护栏：1) 严格 SSRF 内网地址拦截（含重定向逐跳校验）；2) 8 秒超时；3) 正文最多截断至 5000 字。
 */
public class FetchUrlTool implements AgentTool {

    private static final int MAX_CONTENT_CHARS = 5000;
    private static final int MAX_REDIRECTS = 3;
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final HttpClient httpClient;

    public FetchUrlTool() {
        this(HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER) // 禁止盲目跟随重定向，防止通过 302 跳转到内网 IP
                .build());
    }

    FetchUrlTool(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public String name() {
        return "fetch_url";
    }

    @Override
    public String description() {
        return "抓取指定公开网页的纯文本正文（如用户划词的 source_url 或搜索结果链接），用于补全上下文；禁止访问内网地址。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "url", Map.of("type", "string", "description", "必须是以 http:// 或 https:// 开头的公开网页 URL")
                ),
                "required", List.of("url")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        // 1. 取出并校验模型传入的 URL，拦截非 http/https 协议及所有内网/本地 IP
        String rawUrl = arguments.path("url").asText("").trim();
        URI currentUri = validatePublicUrl(rawUrl);

        // 2. 最多手动跟随 3 次 301/302 重定向，且每一跳都必须重新过一次 SSRF 校验（防止公网跳板重定向到 127.0.0.1）
        HttpResponse<String> response = null;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest request = HttpRequest.newBuilder(currentUri)
                    .timeout(TIMEOUT)
                    .header("User-Agent", "SparkEchoBot/1.0 (+study-companion)")
                    .header("Accept", "text/html,text/plain,application/xhtml+xml;q=0.9,*/*;q=0.5")
                    .GET()
                    .build();

            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank()) {
                    throw new IllegalStateException("重定向缺少 Location 头");
                }
                URI next = currentUri.resolve(location);
                currentUri = validatePublicUrl(next.toString());
                continue;
            }
            if (status != 200) {
                throw new IllegalStateException("抓取网页失败，HTTP 状态码: " + status);
            }
            // 3. 请求成功：用 Jsoup 去掉 script/style/nav 标签，抽取干净文本并截断在 5000 字以内
            return extractCleanText(response.body(), currentUri.toString());
        }
        throw new IllegalStateException("重定向次数过多，已终止抓取");
    }

    /**
     * 校验 URL 协议与目标 IP，拦截一切本地/私网/链路本地/保留地址（防 SSRF）。
     */
    static URI validatePublicUrl(String rawUrl) throws Exception {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("url 不能为空");
        }
        URI uri = URI.create(rawUrl);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("仅允许 http/https 协议，已拦截: " + scheme);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 缺少合法主机名");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost) || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")) {
            throw new IllegalArgumentException("出于安全限制，禁止访问本地或内网域名: " + host);
        }

        InetAddress[] addresses = InetAddress.getAllByName(host);
        for (InetAddress addr : addresses) {
            if (isForbiddenAddress(addr)) {
                throw new IllegalArgumentException("出于安全限制，禁止访问内网或保留 IP 地址: " + host);
            }
        }
        return uri;
    }

    static boolean isForbiddenAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // 100.64.0.0/10 (CGNAT) 与 0.0.0.0/8
            if (b0 == 0 || (b0 == 100 && (b1 & 0xC0) == 64)) {
                return true;
            }
        } else if (bytes.length == 16) {
            // IPv6 Unique Local Address (fc00::/7)
            if ((bytes[0] & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    /**
     * 用 Jsoup 剔除脚本/样式/导航标签，抽取可读正文并截断至 MAX_CONTENT_CHARS 以内。
     */
    static String extractCleanText(String html, String sourceUrl) {
        Document doc = Jsoup.parse(html == null ? "" : html, sourceUrl);
        doc.select("script, style, noscript, iframe, svg, nav, footer").remove();
        String title = doc.title().trim();
        String bodyText = doc.body() == null ? "" : doc.body().text().replaceAll("\\s+", " ").trim();
        String combined = title.isEmpty() ? bodyText : ("标题：" + title + "\n正文：" + bodyText);
        if (combined.length() <= MAX_CONTENT_CHARS) {
            return combined;
        }
        return combined.substring(0, MAX_CONTENT_CHARS) + "\n...(正文过长，已截断至 " + MAX_CONTENT_CHARS + " 字)";
    }
}
