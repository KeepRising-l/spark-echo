package com.ray.sparkecho.server.tool.companion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchUrlToolTest {

    @Test
    void ssrfGuardBlocksNonHttpAndPrivateAddresses() {
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("file:///etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("ftp://example.com/a.txt"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("http://localhost:8080/api/health"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("http://127.0.0.1:6379"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("http://192.168.1.10/admin"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("http://10.0.0.1/secret"));
        assertThrows(IllegalArgumentException.class, () -> FetchUrlTool.validatePublicUrl("http://169.254.169.254/latest/meta-data"));
    }

    @Test
    void extractCleanTextStripsScriptsAndTruncatesLongPages() {
        String longBody = "Spring Boot 3 和 pgvector 实战。".repeat(400);
        String html = """
                <html>
                  <head>
                    <title>技术文档</title>
                    <style>body { color: red; }</style>
                    <script>alert('xss');</script>
                  </head>
                  <body>
                    <nav>导航栏忽略</nav>
                    <main>%s</main>
                  </body>
                </html>
                """.formatted(longBody);

        String extracted = FetchUrlTool.extractCleanText(html, "https://example.com/doc");

        assertTrue(extracted.startsWith("标题：技术文档"));
        assertFalse(extracted.contains("alert('xss')"));
        assertFalse(extracted.contains("导航栏忽略"));
        assertTrue(extracted.contains("已截断至 5000 字"));
    }
}
