package io.github.makimma.shell;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class DockerProcess {
    private static final int CLEANUP_SECONDS = 3;

    private DockerProcess() {
    }

    static Result run(List<String> arguments, byte[] input, int timeoutSeconds, int maxOutputBytes)
            throws IOException, InterruptedException {
        var command = new ArrayList<String>(arguments.size() + 1);
        command.add("docker");
        command.addAll(arguments);
        var process = new ProcessBuilder(command).start();

        var workers = Executors.newVirtualThreadPerTaskExecutor();
        try {
            var stdout = workers.submit(() -> capture(process.getInputStream(), maxOutputBytes));
            var stderr = workers.submit(() -> capture(process.getErrorStream(), maxOutputBytes));
            var stdin = workers.submit(() -> {
                try (var stream = process.getOutputStream()) {
                    stream.write(input);
                }
                return null;
            });

            boolean exited = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!exited) {
                process.destroyForcibly();
                if (!process.waitFor(CLEANUP_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("Docker CLI process did not stop after the timeout.");
                }
            }
            if (exited && process.exitValue() == 0) {
                await(stdin);
            }
            var out = await(stdout);
            var err = await(stderr);
            return new Result(exited ? process.exitValue() : null, out.text(), err.text(),
                    out.truncated() || err.truncated());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            workers.shutdownNow();
        }
    }

    private static Output capture(InputStream stream, int maxBytes) throws IOException {
        try (stream) {
            byte[] prefix = stream.readNBytes(maxBytes + 1);
            stream.transferTo(OutputStream.nullOutputStream());
            return new Output(new String(prefix, 0, Math.min(prefix.length, maxBytes), StandardCharsets.UTF_8),
                    prefix.length > maxBytes);
        }
    }

    private static <T> T await(Future<T> future) throws IOException, InterruptedException {
        try {
            return future.get(CLEANUP_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException ex) {
            throw new IOException("Could not exchange data with Docker CLI.", ex.getCause());
        } catch (TimeoutException ex) {
            throw new IOException("Docker CLI streams did not close in time.", ex);
        }
    }

    record Result(Integer exitCode, String stdout, String stderr, boolean truncated) {
        boolean timedOut() {
            return exitCode == null;
        }
    }

    private record Output(String text, boolean truncated) {
    }
}
