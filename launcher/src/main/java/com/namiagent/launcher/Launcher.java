package com.namiagent.launcher;

import com.namiagent.common.Env;
import java.awt.Desktop;
import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.URI;

public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        int result = run();
        if (result != 0) System.exit(result);
    }

    private static int run() {
        try {
            if (Env.getOrDefault("API_KEY", "").isBlank()) {
                System.err.println("请在环境变量或仓库根目录的 .env 中设置 API_KEY。");
                return 1;
            }
            int port = port(Env.getOrDefault("NAMI_INSPECTOR_PORT", ""));
            try (var dirs = CourseDirectories.open()) {
                var hub = new CourseHub(dirs, LessonSession::create);
                try (var server = new LauncherServer(port, hub)) {
                    Runtime.getRuntime().addShutdownHook(new Thread(server::close, "nami-shutdown"));
                    announce(server.url(), Launcher::browse, System.out);
                    server.awaitStop();
                }
            }
            return 0;
        } catch (NumberFormatException invalid) {
            System.err.println("NAMI_INSPECTOR_PORT 需为 1～65535，留空可自动选择端口。");
        } catch (BindException inUse) {
            System.err.println("无法监听本机端口。请检查端口是否占用或清除 NAMI_INSPECTOR_PORT。");
        } catch (IOException | RuntimeException invalid) {
            System.err.println("启动失败。请检查配置和目录权限，确保练习与状态目录未重叠、未被占用或链接到其他位置。");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return 1;
    }

    static int port(String value) {
        if (value.isBlank()) return 0;
        int number = Integer.parseInt(value.strip());
        if (number < 1 || number > 65535) throw new NumberFormatException();
        return number;
    }

    interface Browser { boolean open(URI url) throws IOException; }

    static void announce(URI url, Browser browser, PrintStream out) {
        out.println("Java 课程 " + url);
        try {
            if (browser.open(url)) return;
        } catch (IOException | RuntimeException | java.awt.AWTError ignored) {
            // 桌面不可用时，本机服务仍可通过刚才的链接访问。
        }
        out.println("无法自动打开浏览器，请手动打开上方链接。");
    }

    private static boolean browse(URI url) throws IOException {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) return false;
        Desktop.getDesktop().browse(url);
        return true;
    }
}
