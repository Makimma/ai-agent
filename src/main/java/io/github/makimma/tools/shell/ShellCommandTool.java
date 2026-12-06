package io.github.makimma.tools.shell;

import io.github.makimma.properties.ShellProperties;
import io.github.makimma.shell.DockerShellRunner;
import io.github.makimma.shell.DockerShellRunner.Shell;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.ToolDefinition;
import io.github.makimma.tools.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;

public final class ShellCommandTool implements Tool {
    private static final int MAX_COMMAND_LENGTH = 4096;

    private final ShellProperties properties;
    private final DockerShellRunner runner;

    public ShellCommandTool(ShellProperties properties, DockerShellRunner runner) {
        this.properties = properties;
        this.runner = runner;
    }

    @Override
    public ToolDefinition getDefinition() {
        var parameters = JsonNodeFactory.instance.objectNode().put("type", "object");
        var fields = parameters.putObject("properties");
        var shell = fields.putObject("shell").put("type", "string")
                .put("description", "Choose POSIX sh or PowerShell 7. Both run in a Linux Docker container.");
        shell.putArray("enum").add("sh").add("powershell");
        fields.putObject("command").put("type", "string").put("minLength", 1)
                .put("maxLength", MAX_COMMAND_LENGTH)
                .put("description", "Command or script to execute in the selected shell.");
        fields.putObject("timeout_seconds").put("type", "integer").put("minimum", 1)
                .put("maximum", properties.maxTimeoutSeconds()).put("default", properties.defaultTimeoutSeconds())
                .put("description", "Maximum command execution time in seconds.");
        parameters.putArray("required").add("shell").add("command");
        return new ToolDefinition("shell_command",
                "Run a command in an isolated Docker container. /workspace is read-only and /tmp is temporary.",
                parameters);
    }

    @Override
    public ToolResult execute(JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) {
            return ToolResult.failure("Tool arguments must be a JSON object.");
        }
        var shell = switch (arguments.path("shell").asString("")) {
            case "sh" -> Shell.SH;
            case "powershell" -> Shell.POWERSHELL;
            default -> null;
        };
        if (shell == null) {
            return ToolResult.failure("The 'shell' argument must be 'sh' or 'powershell'.");
        }

        var command = arguments.path("command");
        if (!command.isString() || command.stringValue().isBlank()
                || command.stringValue().length() > MAX_COMMAND_LENGTH || command.stringValue().indexOf('\0') >= 0) {
            return ToolResult.failure("The 'command' argument must be a non-blank string of up to "
                    + MAX_COMMAND_LENGTH + " characters without NUL bytes.");
        }

        var timeout = arguments.get("timeout_seconds");
        int timeoutSeconds = properties.defaultTimeoutSeconds();
        if (timeout != null) {
            if (!timeout.isIntegralNumber() || !timeout.canConvertToInt()
                    || timeout.intValue() < 1 || timeout.intValue() > properties.maxTimeoutSeconds()) {
                return ToolResult.failure("The 'timeout_seconds' argument must be an integer from 1 to "
                        + properties.maxTimeoutSeconds() + ".");
            }
            timeoutSeconds = timeout.intValue();
        }

        try {
            var result = runner.run(shell, command.stringValue(), timeoutSeconds);
            var output = JsonNodeFactory.instance.objectNode()
                    .put("status", result.timedOut() ? "timed_out" : "completed")
                    .put("stdout", result.stdout())
                    .put("stderr", result.stderr())
                    .put("truncated", result.truncated());
            if (result.timedOut()) {
                output.putNull("exit_code").put("timeout_seconds", timeoutSeconds);
                return ToolResult.failure(output.toString());
            }
            output.put("exit_code", result.exitCode());
            return result.exitCode() == 0 ? ToolResult.success(output.toString()) : ToolResult.failure(output.toString());
        } catch (IOException ex) {
            return ToolResult.failure("Could not run the shell command in Docker. " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ToolResult.failure("The shell command was interrupted.");
        }
    }
}
