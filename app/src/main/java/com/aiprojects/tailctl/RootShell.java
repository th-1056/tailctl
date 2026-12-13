package com.aiprojects.tailctl;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Safe Root command runner with strict POSIX quoting, timeout protection,
 * and streaming stdin support for large Taildrop transfers without timeouts.
 */
public final class RootShell {

    public interface StreamProgressListener {
        void onProgress(long bytesWritten, long totalBytes, double bytesPerSec, boolean finalizing);
    }

    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
        }

        public boolean ok() {
            return exitCode == 0;
        }

        public String combined() {
            StringBuilder sb = new StringBuilder();
            if (!stdout.trim().isEmpty()) sb.append(stdout.trim());
            if (!stderr.trim().isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(stderr.trim());
            }
            return sb.toString();
        }
    }

    public static String quote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public static Result run(String script, int timeoutSeconds) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su");
            proc = pb.start();

            OutputStream os = proc.getOutputStream();
            os.write((script + "\nexit $?\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            os.close();

            StreamGobbler outGobbler = new StreamGobbler(proc.getInputStream());
            StreamGobbler errGobbler = new StreamGobbler(proc.getErrorStream());
            Thread tOut = new Thread(outGobbler);
            Thread tErr = new Thread(errGobbler);
            tOut.start();
            tErr.start();

            if (timeoutSeconds > 0) {
                boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                if (!finished) {
                    proc.destroyForcibly();
                    tOut.join(500);
                    tErr.join(500);
                    return new Result(-1, outGobbler.text(), "命令执行超时（" + timeoutSeconds + "s）");
                }
            } else {
                proc.waitFor();
            }
            tOut.join(1000);
            tErr.join(1000);
            return new Result(proc.exitValue(), outGobbler.text(), errGobbler.text());
        } catch (Throwable e) {
            return new Result(-2, "", "无法执行 Root 命令：" + e.getMessage());
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Runs a root command with raw binary stdin streamed from dataIn, with NO timeout.
     * Supports live progress callbacks and immediate cancellation.
     */
    public static Result runWithInputStream(
            String command,
            InputStream dataIn,
            long totalBytes,
            StreamProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<Process> activeProc) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", "exec " + command);
            proc = pb.start();
            if (activeProc != null) activeProc.set(proc);

            StreamGobbler outGobbler = new StreamGobbler(proc.getInputStream());
            StreamGobbler errGobbler = new StreamGobbler(proc.getErrorStream());
            Thread tOut = new Thread(outGobbler);
            Thread tErr = new Thread(errGobbler);
            tOut.start();
            tErr.start();

            long written = 0;
            long startNs = System.nanoTime();
            long lastNotifyNs = startNs;
            Throwable writeError = null;

            byte[] buf = new byte[65536];
            OutputStream os = proc.getOutputStream();
            try {
                int n;
                while ((n = dataIn.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        proc.destroyForcibly();
                        break;
                    }
                    os.write(buf, 0, n);
                    written += n;

                    long nowNs = System.nanoTime();
                    if (listener != null && (nowNs - lastNotifyNs) >= 180_000_000L) {
                        double elapsedSec = Math.max(0.05, (nowNs - startNs) / 1e9);
                        listener.onProgress(written, totalBytes, written / elapsedSec, false);
                        lastNotifyNs = nowNs;
                    }
                }
                os.flush();
            } catch (Throwable we) {
                writeError = we;
            } finally {
                try { os.close(); } catch (Throwable ignored) {}
            }

            if (cancelled != null && cancelled.get()) {
                try { proc.destroyForcibly(); } catch (Throwable ignored) {}
                tOut.join(500);
                tErr.join(500);
                return new Result(-3, outGobbler.text(), "已取消发送");
            }

            if (listener != null && writeError == null) {
                double elapsedSec = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
                listener.onProgress(written, totalBytes, written / elapsedSec, true);
            }

            int code = proc.waitFor();
            tOut.join(1500);
            tErr.join(1500);

            String errText = errGobbler.text();
            if (code != 0) {
                if (errText.trim().isEmpty() && writeError != null) {
                    errText = "写入传输管道失败：" + writeError.getMessage();
                }
                return new Result(code, outGobbler.text(), errText);
            }
            if (writeError != null) {
                return new Result(-4, outGobbler.text(), "读取或传输中断：" + writeError.getMessage());
            }
            return new Result(0, outGobbler.text(), errText);
        } catch (Throwable e) {
            return new Result(-2, "", "无法执行 Root 命令：" + e.getMessage());
        } finally {
            if (activeProc != null) activeProc.compareAndSet(proc, null);
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static final class StreamGobbler implements Runnable {
        private final InputStream in;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        StreamGobbler(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            byte[] tmp = new byte[4096];
            try {
                int n;
                while ((n = in.read(tmp)) != -1) {
                    buf.write(tmp, 0, n);
                }
            } catch (Throwable ignored) {
            }
        }

        String text() {
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
