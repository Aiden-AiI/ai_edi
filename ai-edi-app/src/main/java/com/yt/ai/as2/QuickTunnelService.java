package com.yt.ai.as2;

import com.yt.ai.config.As2Settings;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Restarts the local quick tunnel and writes the new origin into the AS2 self identity. */
@Service
@ConditionalOnProperty(prefix = "edi.as2", name = "tunnel-control-enabled", havingValue = "true")
public class QuickTunnelService {
    static final Pattern TRY_CLOUDFLARE = Pattern.compile("https://[a-z0-9][a-z0-9-]*\\.trycloudflare\\.com");
    private static final long URL_WAIT_MS = 45_000;

    private final As2Settings settings;
    private final As2Runtime runtime;
    private final Host host;

    @Autowired
    public QuickTunnelService(As2Settings settings, As2Runtime runtime) {
        this(settings, runtime, new LocalHost());
    }

    QuickTunnelService(As2Settings settings, As2Runtime runtime, Host host) {
        this.settings = settings;
        this.runtime = runtime;
        this.host = host;
    }

    public synchronized void restartAndApply() throws Exception {
        String origin = origin();
        host.ensureProxy(nginxConfig(), originPort(origin));
        String url = host.restartTunnel(origin);
        String found = extractUrl(url);
        if (found == null)
            throw new IllegalStateException("Cloudflare 未返回 trycloudflare.com 地址");
        runtime.updatePublicAddress(found);
    }

    static String extractUrl(String text) {
        if (text == null)
            return null;
        Matcher matcher = TRY_CLOUDFLARE.matcher(text);
        String found = null;
        while (matcher.find())
            found = matcher.group();
        return found;
    }

    private String origin() {
        String value = settings.getTunnelOrigin();
        if (value == null || value.isBlank())
            throw new IllegalStateException("edi.as2.tunnel-origin 未配置");
        return value.trim();
    }

    private static int originPort(String origin) {
        URI uri = URI.create(origin);
        if (uri.getPort() < 1 || uri.getHost() == null)
            throw new IllegalStateException("隧道上游地址需要主机和端口");
        return uri.getPort();
    }

    private Path nginxConfig() {
        Path configured = Path.of(settings.getTunnelNginxConfig());
        if (configured.isAbsolute() && Files.isRegularFile(configured))
            return configured;
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        Path parent = cwd.getParent();
        for (Path base : parent == null ? List.of(cwd) : List.of(cwd, parent)) {
            Path candidate = base.resolve(configured).normalize();
            if (Files.isRegularFile(candidate))
                return candidate;
        }
        throw new IllegalStateException("找不到 AS2 代理配置 " + configured);
    }

    interface Host {
        void ensureProxy(Path nginxConfig, int port) throws Exception;

        String restartTunnel(String origin) throws Exception;
    }

    static final class LocalHost implements Host {
        @Override
        public void ensureProxy(Path nginxConfig, int port) throws Exception {
            if (portOpen(port))
                return;
            Path nginx = executable("nginx");
            runChecked(nginx, "-t", "-c", nginxConfig.toString());
            runChecked(nginx, "-c", nginxConfig.toString());
            for (int i = 0; i < 30 && !portOpen(port); i++)
                Thread.sleep(100);
            if (!portOpen(port))
                throw new IllegalStateException("本机 AS2 代理未在 " + port + " 监听");
        }

        @Override
        public String restartTunnel(String origin) throws Exception {
            stopMatching(origin);
            Path cloudflared = executable("cloudflared");
            Process process = new ProcessBuilder(cloudflared.toString(), "tunnel", "--url", origin)
                    .redirectErrorStream(true)
                    .start();
            StringBuilder log = new StringBuilder();
            Thread reader = new Thread(() -> drain(process, log), "cloudflared-log");
            reader.setDaemon(true);
            reader.start();
            Files.writeString(Path.of("/tmp/edi-cloudflared.pid"), process.pid() + "\n");
            long deadline = System.currentTimeMillis() + URL_WAIT_MS;
            String found = null;
            while (System.currentTimeMillis() < deadline) {
                found = extractUrl(snapshot(log));
                if (found != null || !process.isAlive())
                    break;
                Thread.sleep(200);
            }
            if (found == null) {
                process.destroyForcibly();
                String tail = snapshot(log);
                if (tail.length() > 500)
                    tail = tail.substring(tail.length() - 500);
                throw new IllegalStateException("Cloudflare 未返回临时地址。" + tail);
            }
            Files.writeString(Path.of("/tmp/edi-cloudflared.url"), found + "\n");
            return found;
        }

        private static void stopMatching(String origin) throws Exception {
            List<ProcessHandle> matches = new ArrayList<>();
            for (Long pid : tunnelPids(origin))
                ProcessHandle.of(pid).ifPresent(matches::add);
            for (ProcessHandle handle : matches)
                handle.destroy();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            for (ProcessHandle handle : matches) {
                long left = deadline - System.nanoTime();
                if (left > 0)
                    handle.onExit().orTimeout(left, TimeUnit.NANOSECONDS).exceptionally(error -> null).join();
                if (handle.isAlive())
                    handle.destroyForcibly();
            }
        }

        private static List<Long> tunnelPids(String origin) throws Exception {
            Process process = new ProcessBuilder("/bin/ps", "-ax", "-o", "pid=,command=").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("无法列出现有 Cloudflare 进程");
            }
            List<Long> pids = new ArrayList<>();
            for (String line : output.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.contains("cloudflared") || !trimmed.contains("tunnel") || !trimmed.contains(origin))
                    continue;
                int space = trimmed.indexOf(' ');
                if (space < 1)
                    continue;
                pids.add(Long.parseLong(trimmed.substring(0, space)));
            }
            return pids;
        }

        private static void drain(Process process, StringBuilder log) {
            try (var input = process.getInputStream()) {
                byte[] buffer = new byte[1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    String chunk = new String(buffer, 0, read, StandardCharsets.UTF_8);
                    synchronized (log) {
                        log.append(chunk);
                        if (log.length() > 16_000)
                            log.delete(0, log.length() - 8_000);
                    }
                }
            } catch (IOException ignored) {
                // The tunnel process owns the log; a closed pipe ends the reader.
            }
        }

        private static String snapshot(StringBuilder log) {
            synchronized (log) {
                return log.toString();
            }
        }

        private static boolean portOpen(int port) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
                return true;
            } catch (IOException error) {
                return false;
            }
        }

        private static void runChecked(Path binary, String... args) throws Exception {
            List<String> command = new ArrayList<>();
            command.add(binary.toString());
            command.addAll(List.of(args));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException(binary.getFileName() + " 执行超时");
            }
            if (process.exitValue() != 0)
                throw new IllegalStateException(binary.getFileName() + " 启动失败。" + output.trim());
        }

        private static Path executable(String name) {
            String path = System.getenv("PATH");
            List<Path> directories = new ArrayList<>();
            if (path != null)
                for (String dir : path.split(java.io.File.pathSeparator))
                    directories.add(Path.of(dir));
            directories.add(Path.of("/opt/homebrew/bin"));
            directories.add(Path.of("/usr/local/bin"));
            for (Path dir : directories) {
                Path candidate = dir.resolve(name);
                if (Files.isExecutable(candidate))
                    return candidate;
            }
            throw new IllegalStateException("未找到 " + name + "，请先执行 brew install " + name);
        }
    }
}
