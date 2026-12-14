package io.github.fragtion.statusback;

import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

final class RootDiagnostics {
    private static final int OUTPUT_LIMIT = 24000;
    private static final String ROOT_CHECK = """
        if [ "$(id -u)" != 0 ]; then
          echo '未取得 Root 权限'
          exit 1
        fi
        """;
    private static final String REPORT = ROOT_CHECK + """
        echo 'Root 权限：已取得'
        set -- $(pidof com.android.systemui)
        pid=$1
        if [ -z "$pid" ]; then
          echo '未找到 SystemUI 主进程'
          exit 0
        fi
        printf '当前 SystemUI 主进程 PID：%s\\n\\n' "$pid"
        echo '模块运行记录'
        recorded=0
        for base in /data/user_de/* /data/user/*; do
          file="$base/com.android.systemui/shared_prefs/%STATUS_FILE%.xml"
          if [ -r "$file" ] && grep -Fq 'name="SystemUI 主进程 PID">'"$pid"'</string>' "$file"; then
            sed -n '/<string name="/ { s/.*<string name="//; s/">/：/; s@</string>.*@@; p; }' "$file"
            recorded=1
            break
          fi
        done
        if [ "$recorded" = 0 ]; then
          echo '未找到当前 PID 的独立运行记录文件。若报告上方已有本次模块回应，以实时回应为准。'
        fi
        echo
        echo '当前主进程的 StatusBack 日志'
        logs=$(logcat -d --pid="$pid" -s StatusBack:V 2>&1 | tail -n 55)
        if [ -z "$logs" ]; then
          echo '未找到日志'
        else
          printf '%s\\n' "$logs"
        fi
        echo
        echo '当前主进程的框架日志（StatusBack）'
        framework=$(logcat -d --pid="$pid" -s LSPosedFramework:V 2>/dev/null |
          grep -Ei 'StatusBack|io[.]github[.]fragtion[.]statusback' | tail -n 18)
        if [ -z "$framework" ]; then
          echo '未找到框架记录'
        else
          printf '%s\\n' "$framework"
        fi
        """.replace("%STATUS_FILE%", RuntimeStatus.FILE);
    private static final String GRANT = ROOT_CHECK + """
        pm grant io.github.fragtion.statusback android.permission.WRITE_SECURE_SETTINGS
        """;
    private static final String RESTART = ROOT_CHECK + """
        set -- $(pidof com.android.systemui)
        if [ "$#" != 1 ]; then
          echo '无法确认唯一的 SystemUI 主进程，未执行重启'
          exit 1
        fi
        old_pid=$1
        case "$old_pid" in
          ''|*[!0-9]*) echo 'SystemUI PID 无效，未执行重启'; exit 1 ;;
        esac
        if [ "$old_pid" -le 1 ] ||
           [ "$(tr '\\000' '\\n' < "/proc/$old_pid/cmdline" 2>/dev/null | head -n 1)" != com.android.systemui ]; then
          echo '进程身份发生变化，未执行重启'
          exit 1
        fi
        if ! kill -TERM "$old_pid"; then
          echo '无法重启 SystemUI 主进程'
          exit 1
        fi
        for attempt in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
          sleep 1
          set -- $(pidof com.android.systemui)
          if [ "$#" = 1 ] && [ "$1" != "$old_pid" ]; then
            printf 'SystemUI 已重启，PID：%s → %s\\n' "$old_pid" "$1"
            exit 0
          fi
        done
        printf '未检测到新的 SystemUI 主进程，原 PID：%s\\n' "$old_pid"
        exit 1
        """;

    private RootDiagnostics() {}

    static Result collect() throws IOException, InterruptedException {
        return run(REPORT);
    }

    private static final String START_CARRIER_WORKER = """
            am startservice --user 0 -n com.sec.phone/.SecPhoneService --es MODE %MODE% || exit 1
            for attempt in 1 2 3 4 5; do
                set -- $(pidof com.sec.phone)
                if [ "$#" = 1 ]; then
                    printf '三星电话服务已启动 · PID %s\\n' "$1"
                    exit 0
                fi
                sleep 1
            done
            echo '已请求启动，但暂未找到三星电话服务的唯一主进程。'
            exit 1
            """.replace("%MODE%", ServiceModeBackground.START_MODE);

    static Result startCarrierWorker() throws IOException, InterruptedException {
        return run(ROOT_CHECK + START_CARRIER_WORKER, 8);
    }

    static Result reloadCarrierWorker() throws IOException, InterruptedException {
        return run(ROOT_CHECK + """
            set -- $(pidof com.sec.phone)
            if [ "$#" -gt 1 ]; then
                echo '三星采集进程有多个 PID，无法安全重载。'
                exit 1
            fi
            if [ "$#" = 1 ]; then
                old_pid=$1
                case "$old_pid" in
                    ''|*[!0-9]*) echo '三星采集进程 PID 无效。'; exit 1 ;;
                esac
                if [ "$old_pid" -le 1 ] ||
                   [ "$(tr '\\000' '\\n' < "/proc/$old_pid/cmdline" 2>/dev/null | head -n 1)" != com.sec.phone ]; then
                    echo '进程身份已变化，未执行重载。'
                    exit 1
                fi
                if ! kill -TERM "$old_pid"; then
                    echo '无法结束旧的三星采集进程。'
                    exit 1
                fi
                for attempt in 1 2 3 4 5; do
                    [ "$(pidof com.sec.phone)" = "$old_pid" ] || break
                    sleep 1
                done
                if [ "$(pidof com.sec.phone)" = "$old_pid" ]; then
                    echo '旧采集进程未退出。'
                    exit 1
                fi
            fi
            """ + START_CARRIER_WORKER, 15);
    }

    static Result collectPhoneProcess() throws IOException, InterruptedException {
        return run(ROOT_CHECK + """
            for process in com.sec.phone com.android.systemui com.android.phone; do
                set -- $(pidof "$process")
                if [ "$#" = 0 ]; then
                    printf '%s 当前未运行。\\n\\n' "$process"
                    continue
                elif [ "$#" != 1 ]; then
                    printf '%s 返回多个 PID：%s。\\n\\n' "$process" "$*"
                    continue
                fi
                printf '%s · PID %s\\n' "$process" "$1"
                limit=26
                if [ "$process" = com.sec.phone ]; then
                    limit=50
                fi
                lines=$(logcat -d -b main -b system --pid="$1" -s StatusBack:I LSPosedFramework:I |
                    sed '/^--------- beginning of /d' | tail -n "$limit")
                if [ -n "$lines" ]; then
                    printf '%s\\n\\n' "$lines"
                else
                    printf '未找到该进程的模块日志。\\n\\n'
                fi
            done
            logcat -d -b main -b system -s Vector:V LSPosed:I |
                grep -Ei 'com\\.sec\\.phone|com\\.android\\.phone|io\\.github\\.fragtion\\.statusback' | tail -n 16
            """);
    }

    static Result grantSettings() throws IOException, InterruptedException {
        return run(GRANT);
    }

    static Result restartSystemUi() throws IOException, InterruptedException {
        return run(RESTART);
    }

    private static Result run(String command) throws IOException, InterruptedException {
        return run(command, 25);
    }

    private static Result run(String command, int timeoutSeconds) throws IOException, InterruptedException {
        if (Build.VERSION.SDK_INT < 26) throw new IOException("Root diagnostics require Android 8 or later");
        Process process = startSu(command);
        StringBuffer output = new StringBuffer();
        Thread reader = new Thread(() -> readOutput(process, output), "StatusBack-root-output");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                return new Result(false, "Root 操作超时。请检查手机上的 Root 授权弹窗后重试。");
            }
            reader.join(1000);
            return new Result(process.exitValue() == 0, output.toString().trim());
        } finally {
            process.destroy();
        }
    }

    private static Process startSu(String command) throws IOException {
        IOException failure;
        try {
            return start("su", command);
        } catch (IOException e) {
            failure = e;
        }
        for (String path : new String[] {"/system/bin/su", "/system/xbin/su"}) {
            if (!new File(path).canExecute()) continue;
            try {
                return start(path, command);
            } catch (IOException e) {
                failure = e;
            }
        }
        throw failure;
    }

    private static Process start(String executable, String command) throws IOException {
        return new ProcessBuilder(executable, "-c", command).redirectErrorStream(true).start();
    }

    private static void readOutput(Process process, StringBuffer output) {
        try (InputStreamReader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] chunk = new char[1024];
            int read;
            while ((read = reader.read(chunk)) != -1) {
                int keep = Math.min(read, OUTPUT_LIMIT - output.length());
                if (keep > 0) output.append(chunk, 0, keep);
            }
        } catch (IOException ignored) {
            // A timeout or exit can close the output pipe.
        }
    }

    static final class Result {
        final boolean success;
        final String text;

        Result(boolean success, String text) {
            this.success = success;
            this.text = text;
        }
    }
}
