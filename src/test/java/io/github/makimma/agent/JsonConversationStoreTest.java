package io.github.makimma.agent;

import io.github.makimma.dto.requests.ChatCompletionRequest.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonConversationStoreTest {
    @Test
    void reportsAnUnsupportedSnapshotAndPreservesTheFile(@TempDir Path directory) throws IOException {
        var store = new JsonConversationStore(directory, JsonMapper.builder().build());
        var session = new ConversationSession();
        session.recordTurn(List.of(new Message("user", "Remember ORION-27"), new Message("assistant", "Saved.")));
        store.save("owner", session);
        Path snapshot;
        try (var files = Files.list(directory)) {
            snapshot = files.findFirst().orElseThrow();
        }
        String unsupported = "{\"schemaVersion\":99,\"summary\":\"\",\"turns\":[]}";
        Files.writeString(snapshot, unsupported);

        assertThatThrownBy(() -> store.load("owner"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Could not load conversation history");
        assertThat(Files.readString(snapshot)).isEqualTo(unsupported);
    }
}
