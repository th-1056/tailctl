package com.aiprojects.tailctl;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Safe Root command runner with strict POSIX quoting and timeout protection.
 */
public final class RootShell {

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

            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                tOut.join(500);
                tErr.join(500);
                return new Result(-1, outGobbler.text(), "命令执行超时（" + timeoutSeconds + "s）");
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
