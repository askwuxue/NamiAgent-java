package com.namiagent.launcher;

import static org.assertj.core.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LauncherTest {
    @TempDir Path root;

    @Test
    void announcesOnlyOnceAfterServingCatalogAndDoesNotStartAnyLessons() throws Exception {
        var dirs = new CourseDirectories(root, root);
        var hub = new CourseHub(dirs, (course, work, state) -> { throw new AssertionError(); });
        var observed = new ArrayList<URI>();
        var log = new ByteArrayOutputStream();
        int port;
        try (var server = new LauncherServer(Launcher.port(""), hub); var http = HttpClient.newHttpClient()) {
            port = server.url().getPort();
            assertThat(port).isPositive();
            Launcher.announce(server.url(), url -> {
                observed.add(url);
                var page = http.sendAsync(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString()).join();
                assertThat(page.body()).contains("data-launcher=\"true\"");
                var catalog = http.sendAsync(HttpRequest.newBuilder(url.resolve("catalog")).build(),
                        HttpResponse.BodyHandlers.ofString()).join();
                assertThat(catalog.body()).contains("\"current\":0", "\"number\":11").doesNotContain("\"ready\"");
                return true;
            }, new PrintStream(log));
            assertThat(observed).containsExactly(server.url());
            assertThat(log.toString()).containsOnlyOnce(server.url().toString()).doesNotContain("手动打开");
            assertThatThrownBy(() -> new LauncherServer(port, hub)).isInstanceOf(BindException.class);
        }
        assertThat(Launcher.port(String.valueOf(port))).isEqualTo(port);
        assertThatThrownBy(() -> Launcher.port("65536")).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> Launcher.port("0")).isInstanceOf(NumberFormatException.class);
    }

    @Test
    void browserUnavailableOrFailedDoesNotLeakDetailsOrRepeatLink() {
        URI url = URI.create("http://127.0.0.1:12345/test/");
        for (Launcher.Browser browser : new Launcher.Browser[]{u -> false, u -> { throw new IOException("private"); }}) {
            var log = new ByteArrayOutputStream();
            Launcher.announce(url, browser, new PrintStream(log));
            assertThat(log.toString()).containsOnlyOnce(url.toString()).contains("手动打开").doesNotContain("private");
        }
    }
}
