package io.github.makimma.shell;

import io.github.makimma.properties.ShellProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public final class DockerShellRunner {
    private static final int DOCKER_TIMEOUT_SECONDS = 10;
    private static final int DOCKER_OUTPUT_BYTES = 4096;
    private static final byte[] EMPTY_INPUT = new byte[0];
    private static final String WORKSPACE = "/workspace";

    private final ShellProperties properties;

    public DockerShellRunner(ShellProperties properties) {
        this.properties = properties;
    }

    public Result run(Shell shell, String command, int timeoutSeconds) throws IOException, InterruptedException {
        var workspace = properties.workspace().toRealPath();
        if (!Files.isDirectory(workspace)) {
            throw new IOException("The shell workspace must be a directory.");
        }

        try (var container = new Container()) {
            var create = new ArrayList<>(List.of("container", "create", "--name", container.name,
                    "--label", "io.github.makimma.shell=true", "--pull", "never", "--network", "none",
                    "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                    "--user", "65534:65534", "--pids-limit", "64", "--memory", "256m", "--memory-swap", "256m",
                    "--cpus", "1", "--init", "--no-healthcheck", "--log-driver", "none",
                    "--tmpfs", "/tmp:rw,noexec,nosuid,nodev,size=16m,mode=1777",
                    "--env", "HOME=/tmp", "--env", "POWERSHELL_TELEMETRY_OPTOUT=1",
                    "--workdir", WORKSPACE));
            create.addAll(workspaceMount(workspace));
            var start = new ArrayList<>(List.of("container", "start", "--attach"));
            byte[] input = EMPTY_INPUT;
            switch (shell) {
                case SH -> {
                    create.addAll(List.of("--interactive", "--entrypoint", "/bin/sh", "--", properties.image(), "-s"));
                    start.add("--interactive");
                    input = (command + "\n").getBytes(StandardCharsets.UTF_8);
                }
                case POWERSHELL -> {
                    String encoded = Base64.getEncoder().encodeToString(command.getBytes(StandardCharsets.UTF_16LE));
                    create.addAll(List.of("--entrypoint", "/usr/bin/pwsh", "--", properties.image(),
                            "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded));
                }
            }
            start.add(container.name);

            requireSuccess(docker(create), "create the shell container");
            var result = DockerProcess.run(start, input, timeoutSeconds, properties.maxOutputBytes());
            if (result.timedOut()) {
                return new Result(null, result.stdout(), result.stderr(), result.truncated());
            }
            int exitCode = readContainerExitCode(container.name, result.stderr());
            return new Result(exitCode, result.stdout(), result.stderr(), result.truncated());
        }
    }

    private static List<String> workspaceMount(Path workspace) {
        if ("\\".equals(workspace.getFileSystem().getSeparator())) {
            return List.of("--volume", workspace + ":" + WORKSPACE + ":ro");
        }
        return List.of("--mount", "type=bind," + csvField("source=" + workspace)
                + ",target=" + WORKSPACE + ",readonly,bind-recursive=disabled");
    }

    private static String csvField(String value) {
        if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static int readContainerExitCode(String name, String startError) throws IOException, InterruptedException {
        var state = docker(List.of("container", "inspect", "--format", "{{.State.Status}} {{.State.ExitCode}}", name));
        requireSuccess(state, "inspect the shell container");
        String status = state.stdout().strip();
        if (!status.startsWith("exited ")) {
            throw new IOException("Docker did not finish running the shell container. " + startError.strip());
        }
        try {
            return Integer.parseInt(status.substring("exited ".length()));
        } catch (NumberFormatException ex) {
            throw new IOException("Docker returned an invalid shell exit code.", ex);
        }
    }

    private static DockerProcess.Result docker(List<String> arguments) throws IOException, InterruptedException {
        return DockerProcess.run(arguments, EMPTY_INPUT, DOCKER_TIMEOUT_SECONDS, DOCKER_OUTPUT_BYTES);
    }

    private static void requireSuccess(DockerProcess.Result result, String action) throws IOException {
        if (result.timedOut()) {
            throw new IOException("Docker timed out trying to " + action + ".");
        }
        if (result.exitCode() != 0) {
            throw new IOException("Docker could not " + action + ". " + result.stderr().strip());
        }
    }

    public enum Shell {
        SH, POWERSHELL
    }

    public record Result(Integer exitCode, String stdout, String stderr, boolean truncated) {
        public boolean timedOut() {
            return exitCode == null;
        }
    }

    private static final class Container implements AutoCloseable {
        private final String name = "ai-agent-shell-" + UUID.randomUUID();

        @Override
        public void close() throws IOException, InterruptedException {
            var result = docker(List.of("container", "rm", "--force", "--volumes", name));
            if (!result.stderr().contains("No such container: " + name)) {
                requireSuccess(result, "remove the shell container");
            }
        }
    }
}
