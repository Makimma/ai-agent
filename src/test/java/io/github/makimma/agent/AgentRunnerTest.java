package io.github.makimma.agent;

import io.github.makimma.clients.llm.LiteLlmApi;
import io.github.makimma.clients.llm.LlmClient;
import io.github.makimma.dto.ToolCall;
import io.github.makimma.dto.requests.ChatCompletionRequest;
import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import io.github.makimma.dto.responses.ChatCompletionResponse;
import io.github.makimma.dto.responses.ChatCompletionResponse.Choice;
import io.github.makimma.exceptions.LlmClientException;
import io.github.makimma.tools.Tool;
import io.github.makimma.tools.workspace.AgentsMdLoader;
import io.github.makimma.tools.workspace.EditFileTool;
import io.github.makimma.tools.workspace.ListTreeTool;
import io.github.makimma.tools.workspace.ReadFileTool;
import io.github.makimma.tools.workspace.SkillsMdLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRunnerTest {
    private static final String ORIGINAL = "# Old title\n";
    private static final String UPDATED = "# New title\n";
    private static final String READ_ARGS = """
            {"path":"notes.md"}
            """;
    private static final String EDIT_ARGS = """
            {"path":"notes.md","old_text":"# Old title","new_text":"# New title"}
            """;

    @TempDir
    Path workspace;

    private final List<ChatCompletionRequest> requests = new ArrayList<>();

    @Test
    void returnsDirectTextAnswer() throws IOException {
        var runner = runner(1, List.of(), text("Direct answer"));

        assertThat(runner.run("Hello")).isEqualTo("Direct answer");
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().messages()).containsExactly(new Message("user", "Hello"));
    }

    @Test
    void keepsRepliesInTheirOwnSession() throws IOException {
        var runner = runner(1, List.of(), text("Code saved"), text("ORION-27"), text("Fresh session"));
        var session = new ConversationSession();

        assertThat(runner.run("Remember ORION-27", session)).isEqualTo("Code saved");
        assertThat(runner.run("Recall the code", session)).isEqualTo("ORION-27");
        assertThat(runner.run("Start separately", new ConversationSession())).isEqualTo("Fresh session");

        assertThat(requests.get(1).messages()).containsExactly(
                new Message("user", "Remember ORION-27"),
                new Message("assistant", "Code saved"),
                new Message("user", "Recall the code"));
        assertThat(requests.get(2).messages()).containsExactly(new Message("user", "Start separately"));
    }

    @Test
    void keepsCompletedToolResultsAfterAGatewayFailure() throws IOException {
        Path file = Files.writeString(workspace.resolve("notes.md"), ORIGINAL);
        var edit = toolCall("edit-1", "edit_file", EDIT_ARGS);
        var runner = runner(1, fileTools(), request -> switch (requests.size()) {
            case 1 -> calls(edit);
            case 2 -> throw new LlmClientException("Gateway unavailable.");
            case 3 -> text("The edit succeeded.");
            default -> throw new AssertionError("Unexpected gateway request.");
        });
        var session = new ConversationSession();

        assertThatThrownBy(() -> runner.run("Change the title", session))
                .isInstanceOf(LlmClientException.class).hasMessage("Gateway unavailable.");
        assertThat(runner.run("Did the edit succeed?", session)).isEqualTo("The edit succeeded.");

        var messages = requests.getLast().messages();
        assertThat(messages).hasSize(5).startsWith(
                new Message("user", "Change the title"),
                new Message("assistant", null, List.of(edit), null),
                new Message("tool", "Replaced one occurrence in the file.", null, "edit-1"))
                .endsWith(new Message("user", "Did the edit succeed?"));
        assertThat(messages.get(3).role()).isEqualTo("assistant");
        assertThat(messages.get(3).content()).contains("interrupted");
        assertThat(Files.readString(file)).isEqualTo(UPDATED);
    }

    @Test
    void readsAndEditsFileInSeparateRounds() throws IOException {
        Path file = Files.writeString(workspace.resolve("notes.md"), ORIGINAL);
        var read = toolCall("read-1", "read_file", READ_ARGS);
        var edit = toolCall("edit-1", "edit_file", EDIT_ARGS);
        var runner = runner(2, fileTools(), calls(read), calls(edit), text("Title changed"));
        String prompt = "Read notes.md and rename its title.";

        assertThat(runner.run(prompt)).isEqualTo("Title changed");
        assertThat(Files.readString(file)).isEqualTo(UPDATED);
        assertThat(requests).hasSize(3);
        for (var request : requests) {
            assertThat(request.tools()).extracting(tool -> tool.function().name())
                    .containsExactly("read_file", "edit_file");
        }
        assertThat(requests.get(1).messages()).containsExactly(
                new Message("user", prompt),
                new Message("assistant", null, List.of(read), null),
                new Message("tool", ORIGINAL, null, "read-1")
        );
        assertThat(requests.get(2).messages()).startsWith(requests.get(1).messages().toArray(Message[]::new))
                .endsWith(new Message("assistant", null, List.of(edit), null),
                        new Message("tool", "Replaced one occurrence in the file.", null, "edit-1"));
    }

    @Test
    void reportsEachResultInABatchUsingItsOwnCallId() throws IOException {
        Files.writeString(workspace.resolve("notes.md"), ORIGINAL);
        var batch = calls(
                toolCall("ok", "read_file", READ_ARGS),
                toolCall("unknown", "unknown_tool", "{}"),
                toolCall("invalid-json", "read_file", READ_ARGS + "{}"),
                toolCall("missing-file", "read_file", "{\"path\":\"missing.md\"}")
        );
        var runner = runner(1, fileTools(), batch, text("Results received"));

        assertThat(runner.run("Read these files.")).isEqualTo("Results received");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1).messages()).endsWith(
                new Message("tool", ORIGINAL, null, "ok"),
                new Message("tool", "Error: Unsupported tool call.", null, "unknown"),
                new Message("tool", "Error: Tool arguments must be a valid JSON object.", null, "invalid-json"),
                new Message("tool", "Error: The requested file was not found.", null, "missing-file")
        );
    }

    @Test
    void stopsBeforeExecutingBatchBeyondTheLimit() throws IOException {
        Path file = Files.writeString(workspace.resolve("notes.md"), ORIGINAL);
        var runner = runner(1, fileTools(), calls(toolCall("read-1", "read_file", READ_ARGS)),
                calls(toolCall("edit-1", "edit_file", EDIT_ARGS)));

        assertThatThrownBy(() -> runner.run("Read and edit the file."))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Tool round limit reached (1).");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1).messages()).endsWith(new Message("tool", ORIGINAL, null, "read-1"));
        assertThat(Files.readString(file)).isEqualTo(ORIGINAL);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "edit-1"})
    void rejectsWholeBatchIfAnyCallIdIsInvalid(String invalidId) throws IOException {
        Path file = Files.writeString(workspace.resolve("notes.md"), ORIGINAL);
        var batch = calls(toolCall("edit-1", "edit_file", EDIT_ARGS), toolCall(invalidId, "read_file", READ_ARGS));
        var runner = runner(1, fileTools(), batch);

        assertThatThrownBy(() -> runner.run("Edit the file."))
                .isInstanceOf(LlmClientException.class)
                .hasMessageContaining("tool call");
        assertThat(requests).hasSize(1);
        assertThat(Files.readString(file)).isEqualTo(ORIGINAL);
    }

    @Test
    void rejectsBlankPromptBeforeSendingARequest() throws IOException {
        var runner = runner(1, List.of());

        assertThatThrownBy(() -> runner.run(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("prompt");
        assertThat(requests).isEmpty();
    }

    @Test
    void includesRootInstructionsBeforeTheUserPrompt() throws IOException {
        Files.writeString(workspace.resolve("AGENTS.md"), "Use root project conventions.");
        var runner = runner(1, List.of(), text("Direct answer"));

        assertThat(runner.run("Hello")).isEqualTo("Direct answer");
        var messages = requests.getFirst().messages();
        assertThat(messages).hasSize(2);
        assertThat(messages.getFirst().role()).isEqualTo("system");
        assertThat(messages.getFirst().content()).contains("AGENTS.md", "Use root project conventions.");
        assertThat(messages.getLast()).isEqualTo(new Message("user", "Hello"));
    }

    @Test
    void rebuildsScopedInstructionsWhenTheTargetDirectoryChanges() throws IOException {
        Path src = Files.createDirectories(workspace.resolve("src/main"));
        Path docs = Files.createDirectory(workspace.resolve("docs"));
        Files.writeString(workspace.resolve("AGENTS.md"), "Root instructions");
        Files.writeString(src.getParent().resolve("AGENTS.md"), "Source instructions");
        Files.writeString(src.resolve("AGENTS.md"), "Nested instructions");
        Files.writeString(docs.resolve("AGENTS.md"), "Docs instructions");
        Files.writeString(src.resolve("notes.md"), ORIGINAL);
        var runner = runner(2, List.of(new ReadFileTool(workspace), new ListTreeTool(workspace)),
                calls(toolCall("read-src", "read_file", "{\"path\":\"src/main/notes.md\"}")),
                calls(toolCall("tree-docs", "list_tree", "{\"path\":\"docs\"}")),
                text("Done"));

        assertThat(runner.run("Read source notes and list docs.")).isEqualTo("Done");
        assertThat(requests.getFirst().messages().getFirst().content()).contains("Root instructions")
                .doesNotContain("Source instructions", "Nested instructions", "Docs instructions");
        var sourceMessages = requests.get(1).messages();
        assertThat(sourceMessages.getFirst().content())
                .containsSubsequence("Root instructions", "Source instructions", "Nested instructions")
                .doesNotContain("Docs instructions");
        assertThat(sourceMessages.getLast()).isEqualTo(new Message("tool", ORIGINAL, null, "read-src"));
        assertThat(requests.getLast().messages().getFirst().content())
                .containsSubsequence("Root instructions", "Docs instructions")
                .doesNotContain("Source instructions", "Nested instructions");
    }

    @Test
    void defersTheWholeBatchOfEditsToAnUnseenScopeUntilTheModelGetsItsInstructions() throws IOException {
        Path src = Files.createDirectory(workspace.resolve("src"));
        Files.writeString(src.resolve("AGENTS.md"), "Keep headings under 40 characters.");
        Path file = Files.writeString(src.resolve("notes.md"), ORIGINAL);
        String scopedEdit = EDIT_ARGS.replace("notes.md", "src/notes.md");
        var runner = runner(2, fileTools(), request -> switch (requests.size()) {
            case 1 -> calls(toolCall("early-1", "edit_file", scopedEdit), toolCall("early-2", "edit_file", scopedEdit));
            case 2 -> {
                assertThat(file).hasContent(ORIGINAL);
                var messages = request.messages();
                assertThat(messages.getFirst().role()).isEqualTo("system");
                assertThat(messages.getFirst().content()).contains("Keep headings under 40 characters.");
                assertThat(messages.get(3).toolCallId()).isEqualTo("early-1");
                assertThat(messages.get(4).toolCallId()).isEqualTo("early-2");
                assertThat(messages.get(3).content()).contains("Edit deferred.");
                assertThat(messages.get(4).content()).contains("Edit deferred.");
                yield calls(toolCall("after-instructions", "edit_file", scopedEdit));
            }
            case 3 -> {
                assertThat(file).hasContent(UPDATED);
                yield text("Title changed");
            }
            default -> throw new AssertionError("Unexpected gateway request.");
        });

        assertThat(runner.run("Change the title in src/notes.md.")).isEqualTo("Title changed");
    }

    @Test
    void reportsUnreadableScopedInstructionsWithoutEditingTheFile() throws IOException {
        Path src = Files.createDirectory(workspace.resolve("src"));
        Files.write(src.resolve("AGENTS.md"), new byte[]{(byte) 0xC3, 0x28});
        Path file = Files.writeString(src.resolve("notes.md"), ORIGINAL);
        var edit = toolCall("edit-1", "edit_file", EDIT_ARGS.replace("notes.md", "src/notes.md"));
        var runner = runner(1, fileTools(), calls(edit), text("Could not edit"));

        assertThat(runner.run("Change the title in src/notes.md.")).isEqualTo("Could not edit");
        assertThat(Files.readString(file)).isEqualTo(ORIGINAL);
        var result = requests.getLast().messages().getLast();
        assertThat(result.toolCallId()).isEqualTo("edit-1");
        assertThat(result.content()).contains("Could not read workspace instructions", "AGENTS.md");
    }

    @Test
    void disclosesSkillMetadataBeforeLoadingTheSelectedSkillAndItsReference() throws IOException {
        Files.writeString(workspace.resolve("AGENTS.md"), "Root project rules");
        Path source = Files.createDirectory(workspace.resolve("src"));
        Files.writeString(source.resolve("AGENTS.md"), "Source directory rules");
        Path notes = Files.writeString(source.resolve("notes.md"), ORIGINAL);
        Path skills = Files.createDirectories(workspace.resolve(".agents/skills"));

        Path workflow = Files.createDirectories(skills.resolve("title-workflow/references"));
        String skill = """
                ---
                name: title-workflow
                description: Update project headings.
                ---
                Follow the instructions in references/title.md.
                """;
        Files.writeString(workflow.getParent().resolve("SKILL.md"), skill);
        String reference = "Use # New title as the replacement heading.";
        Files.writeString(workflow.resolve("title.md"), reference);
        Files.writeString(Files.createDirectory(skills.resolve("code-review")).resolve("SKILL.md"), """
                ---
                name: code-review
                description: Review files for bugs.
                ---
                Unselected skill body.
                """);
        Files.writeString(Files.createDirectory(skills.resolve("broken")).resolve("SKILL.md"), """
                ---
                name: broken
                description: [invalid YAML
                ---
                Broken skill body.
                """);

        var runner = runner(4, fileTools(),
                calls(toolCall("skill", "read_file", "{\"path\":\".agents/skills/title-workflow/SKILL.md\"}")),
                calls(toolCall("reference", "read_file",
                        "{\"path\":\".agents/skills/title-workflow/references/title.md\"}")),
                calls(toolCall("read", "read_file", "{\"path\":\"src/notes.md\"}")),
                calls(toolCall("edit", "edit_file", EDIT_ARGS.replace("notes.md", "src/notes.md"))),
                text("Title changed"));

        assertThat(runner.run("Update the heading of src/notes.md using the matching skill."))
                .isEqualTo("Title changed");
        assertThat(requests).hasSize(5);
        for (var request : requests) {
            assertThat(request.messages().getFirst().role()).isEqualTo("system");
            assertThat(request.messages().getFirst().content())
                    .contains("Root project rules", "title-workflow", "Update project headings.",
                            ".agents/skills/title-workflow/SKILL.md", "code-review", "Review files for bugs.")
                    .doesNotContain("Follow the instructions in references/title.md.", "Unselected skill body.",
                            "Broken skill body.", "\"name\":\"broken\"", reference);
        }
        assertThat(requests.get(1).messages().getLast()).isEqualTo(new Message("tool", skill, null, "skill"));
        assertThat(requests.get(2).messages().getLast()).isEqualTo(new Message("tool", reference, null, "reference"));
        assertThat(requests.get(3).messages().getFirst().content()).contains("Source directory rules");
        assertThat(notes).hasContent(UPDATED);
    }

    private List<Tool> fileTools() throws IOException {
        return List.of(new ReadFileTool(workspace), new EditFileTool(workspace));
    }

    private AgentRunner runner(int maxRounds, List<Tool> tools, ChatCompletionResponse... responses) throws IOException {
        var pending = new ArrayDeque<>(List.of(responses));
        return runner(maxRounds, tools, request -> pending.removeFirst());
    }

    private AgentRunner runner(int maxRounds, List<Tool> tools, LiteLlmApi gateway) throws IOException {
        var client = new LlmClient(request -> {
            requests.add(request);
            return gateway.complete(request);
        });
        return new AgentRunner(client, "agent-model", JsonMapper.builder().build(), tools, maxRounds,
                new AgentsMdLoader(workspace), new SkillsMdLoader(workspace));
    }

    private static ToolCall toolCall(String id, String name, String arguments) {
        return new ToolCall(id, "function", new ToolCall.FunctionCall(name, arguments));
    }

    private static ChatCompletionResponse calls(ToolCall... calls) {
        return new ChatCompletionResponse(List.of(new Choice(
                new ChatCompletionResponse.Message(null, List.of(calls))
        )));
    }

    private static ChatCompletionResponse text(String content) {
        return new ChatCompletionResponse(List.of(new Choice(new ChatCompletionResponse.Message(content))));
    }
}
