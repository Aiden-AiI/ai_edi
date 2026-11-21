#!/usr/bin/env python3
"""Start/stop local development services; keep each project's ports separate."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
import webbrowser

ROOT = Path(__file__).resolve().parent.parent
GATEWAY = (ROOT / "ai-mcp-gateway-app").is_dir()
MODULE = "ai-mcp-gateway-app" if GATEWAY else "ai-edi-app"
STATE = ROOT / "data/dev"
JAR = ROOT / MODULE / "target" / (MODULE + ".jar")
PORT = 18091 if GATEWAY else 8091
# ai-edi 的管理接口现在需要登录会话，健康探测不能打受保护路径，改用 /readyz。
HEALTH = ("/api-gateway/admin/query_gateway_config_list" if GATEWAY
          else "/readyz")
# 网关探测看业务码，ai-edi 探测看 HTTP 状态与 status 字段。
HEALTH_API = GATEWAY
PAGE = ("http://127.0.0.1:18093/admin.html#dashboard" if GATEWAY
        else "http://127.0.0.1:8091/#/partners")
FREE_MODEL_PORT = 18899


def healthy(port, path, api=False):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=3) as r:
            body = r.read()
            status = r.status
    except Exception:
        return False
    if api:
        return json.loads(body).get("code") == "0000"
    if path == "/readyz":
        return status == 200 and json.loads(body).get("status") == "UP"
    return b"MCP Gateway" in body


def port_pid(port):
    result = subprocess.run(["lsof", "-tiTCP:" + str(port), "-sTCP:LISTEN"],
                            capture_output=True, text=True)
    ids = set(result.stdout.split())
    if len(ids) > 1:
        raise RuntimeError(f"端口 {port} 有多个监听进程，请先检查 lsof。")
    return int(next(iter(ids))) if ids else None


def owned(pid, frontend=False):
    result = subprocess.run(["ps", "-p", str(pid), "-o", "command="],
                            capture_output=True, text=True)
    command = result.stdout
    if frontend:
        return "http.server" in command and str(ROOT / "docs/dev-ops/nginx/html") in command
    # A manually launched JAR can use a relative path; verify its working directory.
    relative_jar = f"{MODULE}/target/{MODULE}.jar"
    if "-jar " + relative_jar in command:
        cwd = subprocess.run(["lsof", "-a", "-p", str(pid), "-d", "cwd", "-Fn"],
                             capture_output=True, text=True)
        if "n" + str(ROOT) in cwd.stdout.splitlines():
            return True
    return (str(JAR) in command or
            (str(ROOT / MODULE / "target/classes") in command and
             "com.yt.ai.Application" in command))


def save_pid(name, pid):
    (STATE / (name + ".pid")).write_text(str(pid))


def launch(name, command, env):
    log = STATE / (name + ".log")
    with log.open("ab") as output:
        child = subprocess.Popen(command, cwd=ROOT, env=env, stdin=subprocess.DEVNULL,
                                 stdout=output, stderr=subprocess.STDOUT,
                                 start_new_session=True)
    save_pid(name, child.pid)
    return child, log


def wait_ready(child, port, path, api, log):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if child.poll() is not None:
            raise RuntimeError(f"服务启动失败，查看日志：{log}")
        if healthy(port, path, api):
            return
        time.sleep(1)
    raise RuntimeError(f"服务在 90 秒内未就绪，查看日志：{log}")


def http_up(port, path):
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(f"http://127.0.0.1:{port}{path}", timeout=3):
            return True
    except urllib.error.HTTPError:
        return True
    except Exception:
        return False


def stop_port(port, name, frontend=False):
    pid = port_pid(port)
    if not pid:
        return
    if not owned(pid, frontend):
        raise RuntimeError(f"端口 {port} 被其他项目占用（PID {pid}），未停止该进程。")
    print(f"停止 {name}（PID {pid}）…", flush=True)
    os.kill(pid, signal.SIGTERM)
    deadline = time.monotonic() + 70
    while time.monotonic() < deadline:
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            (STATE / (name + ".pid")).unlink(missing_ok=True)
            return
        time.sleep(1)
    raise RuntimeError(f"PID {pid} 仍未退出，请检查日志后重试；没有强制终止。")


def start(args):
    env = os.environ.copy()
    java_home = env.get("JAVA_HOME")
    fallback = Path("/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home")
    if not java_home and sys.platform == "darwin":
        detected = subprocess.run(["/usr/libexec/java_home", "-v", "17"],
                                  capture_output=True, text=True)
        if detected.returncode == 0 and detected.stdout.strip():
            java_home = detected.stdout.strip()
    if not java_home and fallback.is_dir():
        java_home = str(fallback)
    java = str(Path(java_home) / "bin/java") if java_home else shutil.which("java")
    if not java:
        raise RuntimeError("未找到 Java，请安装 JDK 17 并设置 JAVA_HOME。")
    if java_home:
        env["JAVA_HOME"] = java_home
        env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")

    pid = port_pid(PORT)
    if pid and not owned(pid):
        raise RuntimeError(f"端口 {PORT} 被其他项目占用（PID {pid}）。")
    if not pid and not args.no_build:
        if not shutil.which("mvn"):
            raise RuntimeError("未找到 Maven，请先安装 Maven。")
        print("构建项目（跳过测试）…", flush=True)
        subprocess.run(["mvn", "-pl", MODULE, "-am", "package", "-DskipTests"],
                       cwd=ROOT, env=env, check=True)
    if pid:
        if not healthy(PORT, HEALTH, HEALTH_API):
            raise RuntimeError(f"已有本项目进程占用 {PORT}，但 API 未就绪，请检查或重启。")
        save_pid("backend", pid)
        print(f"复用已有后端（PID {pid}，端口 {PORT}）", flush=True)
    else:
        if not JAR.is_file():
            raise RuntimeError("没有构建好的 JAR，请去掉 --no-build 后重新启动。")
        command = [java, "-jar", str(JAR), "--spring.profiles.active=dev",
                   "--server.address=127.0.0.1", f"--server.port={PORT}"]
        if GATEWAY:
            command += ["--server.servlet.context-path=/api-gateway",
                        "--redis.sdk.config.enabled=false"]
        child, log = launch("backend", command, env)
        wait_ready(child, PORT, HEALTH, HEALTH_API, log)
        print(f"后端已就绪（PID {child.pid}，端口 {PORT}）", flush=True)

    if GATEWAY:
        pid = port_pid(18093)
        if pid:
            if not owned(pid, True) or not healthy(18093, "/admin.html"):
                raise RuntimeError("管理页端口 18093 被其他服务占用。")
            save_pid("frontend", pid)
        else:
            child, log = launch("frontend", [sys.executable, "-m", "http.server",
                                "18093", "--bind", "127.0.0.1", "--directory",
                                str(ROOT / "docs/dev-ops/nginx/html")], env)
            wait_ready(child, 18093, "/admin.html", False, log)
    print(f"打开页面：{PAGE}\n日志目录：{STATE}", flush=True)
    if not args.no_open:
        webbrowser.open(PAGE)


def main():
    parser = argparse.ArgumentParser(description="本机一键启动、停止、重启和检查状态")
    parser.add_argument("action", nargs="?", default="start",
                        choices=["start", "stop", "restart", "status"])
    parser.add_argument("--no-build", action="store_true", help="复用已有 JAR，不重新打包")
    parser.add_argument("--no-open", action="store_true", help="不自动打开浏览器")
    args = parser.parse_args()
    STATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (STATE / "launcher.lock").open("w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError("另一个启动脚本正在执行，请等待它完成。")
        if args.action == "status":
            print(f"后端 {PORT}: " + ("就绪" if healthy(PORT, HEALTH, HEALTH_API) else "未就绪"))
            if GATEWAY:
                print("管理页 18093: " + ("就绪" if healthy(18093, "/admin.html") else "未就绪"))
            else:
                ready = http_up(FREE_MODEL_PORT, "/v1/models")
                print(f"外部模型服务 {FREE_MODEL_PORT}（由 deepseek-harness 独立管理）: "
                      + ("可连接" if ready else "不可连接"))
            return
        if args.action in ["stop", "restart"]:
            if GATEWAY:
                stop_port(18093, "frontend", True)
            stop_port(PORT, "backend")
            if args.action == "stop":
                print("已停止本项目服务。")
                return
        start(args)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, subprocess.CalledProcessError) as error:
        print(f"启动操作失败：{error}", file=sys.stderr)
        sys.exit(1)
