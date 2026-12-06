package io.github.makimma;

import com.sun.net.httpserver.HttpServer;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "shell.integration", matches = "true")
class MainShellTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SAMPLE = "Привет из Docker";

    @Test
    @Timeout(75)
    void mainRunsBothShellsAndReturnsSandboxResults(@TempDir Path temp) throws Exception {
        var workspace = Files.createDirectory(temp.resolve("shell workspace, test"));
        if (workspace.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(workspace, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        Files.writeString(workspace.resolve("demo sample.txt"), SAMPLE);
        var existingContainers = shellContainers();
        var requests = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        var gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                try {
                    var body = JSON.writeValueAsBytes(gatewayReply(
                            JSON.readTree(exchange.getRequestBody()), requests.incrementAndGet()));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (Throwable ex) {
                    failure.set(ex);
                    exchange.sendResponseHeaders(500, -1);
                }
            }
        });
        gateway.start();
        try {
            Path demoSessions = temp.resolve("demo-sessions");
            String output = runMain(gateway.getAddress().getPort(), workspace, demoSessions);
            assertThat(requests.get()).isEqualTo(2);
            assertThat(output).contains("Shell checks passed.");
            assertThat(workspace.resolve("blocked.txt")).doesNotExist();
            assertThat(demoSessions).doesNotExist();
            assertThat(shellContainers()).containsExactlyInAnyOrderElementsOf(existingContainers);
        } finally {
            gateway.stop(0);
            if (failure.get() != null) {
                throw new AssertionError("Unexpected LiteLLM request.", failure.get());
            }
        }
    }

    private static ChatCompletionResponse gatewayReply(JsonNode request, int index) {
        if (index == 1) {
            var shellDefinition = request.path("tools").valueStream()
                    .map(tool -> tool.path("function"))
                    .filter(tool -> "shell_command".equals(tool.path("name").asString()))
                    .findFirst().orElseThrow();
            assertThat(shellDefinition.path("parameters").path("properties").path("shell").path("enum").toString())
                    .isEqualTo("[\"sh\",\"powershell\"]");
            return reply(new ChatCompletionResponse.Message(null, List.of(
                    call("linux", "sh", "pwd\ncat 'demo sample.txt'\nprintf 'sh stderr\\n' >&2", 10),
                    call("pwsh", "powershell", "$PSVersionTable.PSVersion.ToString()\n(Get-Location).Path"
                            + "\nGet-Content -LiteralPath 'demo sample.txt'", 10),
                    call("exit", "powershell", "exit 7", 10),
                    call("readonly", "sh", "printf denied > blocked.txt", 10),
                    call("network", "sh", "ls -1 /sys/class/net", 10),
                    call("output", "sh", "head -c 50000 /dev/zero | tr '\\000' 'x'"
                            + "\nhead -c 50000 /dev/zero | tr '\\000' 'y' >&2", 10),
                    call("timeout", "sh", "printf 'started\\n'\nsleep 30", 2),
                    call("invalid", "cmd", "echo ignored", 10))));
        }
        assertThat(index).isEqualTo(2);

        var results = request.path("messages").valueStream()
                .filter(message -> "tool".equals(message.path("role").asString())).toList();
        assertThat(results).hasSize(8);

        var linux = toolResult(results.get(0), "linux", false);
        assertThat(linux.path("exit_code").intValue()).isZero();
        assertThat(linux.path("stdout").asString().lines().toList()).containsExactly("/workspace", SAMPLE);
        assertThat(linux.path("stderr").asString().strip()).isEqualTo("sh stderr");

        var pwsh = toolResult(results.get(1), "pwsh", false);
        assertThat(pwsh.path("exit_code").intValue()).isZero();
        assertThat(pwsh.path("stdout").asString().lines().toList())
                .hasSize(3).first().asString().startsWith("7.");
        assertThat(pwsh.path("stdout").asString().lines().skip(1).toList()).containsExactly("/workspace", SAMPLE);

        assertThat(toolResult(results.get(2), "exit", true).path("exit_code").intValue()).isEqualTo(7);
        assertThat(toolResult(results.get(3), "readonly", true).path("exit_code").intValue()).isPositive();
        assertThat(toolResult(results.get(4), "network", false).path("stdout").asString().strip()).isEqualTo("lo");

        var output = toolResult(results.get(5), "output", false);
        assertThat(output.path("truncated").asBoolean()).isTrue();
        assertThat(output.path("stdout").asString()).isEqualTo("x".repeat(128));
        assertThat(output.path("stderr").asString()).isEqualTo("y".repeat(128));

        var timeout = toolResult(results.get(6), "timeout", true);
        assertThat(timeout.path("status").asString()).isEqualTo("timed_out");
        assertThat(timeout.path("exit_code").isNull()).isTrue();
        assertThat(timeout.path("stdout").asString().strip()).isEqualTo("started");
        assertThat(results.get(7).path("tool_call_id").asString()).isEqualTo("invalid");
        assertThat(results.get(7).path("content").asString()).startsWith("Error: The 'shell' argument");
        return reply(new ChatCompletionResponse.Message("Shell checks passed."));
    }

    private static JsonNode toolResult(JsonNode result, String id, boolean failed) {
        assertThat(result.path("tool_call_id").asString()).isEqualTo(id);
        String content = result.path("content").asString();
        if (failed) {
            assertThat(content).startsWith("Error: ");
            content = content.substring("Error: ".length());
        } else {
            assertThat(content).startsWith("{");
        }
        return JSON.readTree(content);
    }

    private static ToolCall call(String id, String shell, String command, int timeout) {
        var arguments = JSON.createObjectNode().put("shell", shell).put("command", command)
                .put("timeout_seconds", timeout);
        return new ToolCall(id, "function", new ToolCall.FunctionCall("shell_command", arguments.toString()));
    }

    private static ChatCompletionResponse reply(ChatCompletionResponse.Message message) {
        return new ChatCompletionResponse(List.of(new ChatCompletionResponse.Choice(message)));
    }

    private static String runMain(int gatewayPort, Path workspace, Path sessions) throws IOException {
        var originalOutput = System.out;
        var captured = new ByteArrayOutputStream();
        try (var output = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(output);
            Main.main(new String[]{
                    "--llm.base-url=http://127.0.0.1:" + gatewayPort, "--llm.api-key=shell-integration-test",
                    "--llm.model=agent-model", "--spring.main.banner-mode=off", "--logging.level.root=off",
                    "--agent.demo-prompt=Run shell sandbox checks",
                    "--agent.sessions.directory=" + sessions,
                    "--mcp.servers.test.url=http://127.0.0.1:" + gatewayPort + "/missing",
                    "--agent.shell.enabled=true", "--agent.shell.workspace=" + workspace,
                    "--agent.shell.max-output-bytes=128"
            });
        } finally {
            System.setOut(originalOutput);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static List<String> shellContainers() throws IOException, InterruptedException {
        var process = new ProcessBuilder("docker", "container", "ls", "--all", "--quiet",
                "--filter", "label=io.github.makimma.shell=true").redirectErrorStream(true).start();
        try {
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).withFailMessage(output).isZero();
            return output.lines().toList();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
