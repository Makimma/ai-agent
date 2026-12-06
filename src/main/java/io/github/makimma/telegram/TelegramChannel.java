package io.github.makimma.telegram;

import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.Chat;
import com.pengrad.telegrambot.model.Update;
import com.pengrad.telegrambot.request.GetUpdates;
import com.pengrad.telegrambot.request.SendMessage;
import io.github.makimma.agent.AgentTaskService;
import io.github.makimma.exceptions.LlmBudgetExceededException;
import io.github.makimma.properties.TelegramProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class TelegramChannel implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(TelegramChannel.class);
    private static final int MAX_MESSAGE_LENGTH = 4096;
    private static final int MAX_RETRY_WAIT_SECONDS = 30;

    private final TelegramBot bot;
    private final long ownerId;
    private final ExecutorService replies = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("telegram-reply-", 0).factory());
    private boolean receiving;
    private int lastUpdateId = -1;

    public TelegramChannel(TelegramProperties properties) {
        this.ownerId = properties.getOwnerId();
        String baseUrl = properties.getApiUrl().replaceAll("/+$", "");
        this.bot = new TelegramBot.Builder(properties.getToken())
                .apiUrl(baseUrl + "/bot")
                .updateListenerSleep(1000)
                .build();
    }

    public synchronized void start(AgentTaskService tasks, String sessionId) {
        receiving = true;
        bot.setUpdatesListener(updates -> receive(updates, tasks, sessionId), failure -> {
            var response = failure.response();
            if (response == null) {
                LOGGER.warn("Could not receive updates from Telegram.");
            } else {
                LOGGER.warn("Telegram getUpdates failed with code {}.", response.errorCode());
            }
        }, new GetUpdates().timeout(25).allowedUpdates("message"));
        LOGGER.info("Telegram bot polling started.");
    }

    private synchronized int receive(List<Update> updates, AgentTaskService tasks, String sessionId) {
        if (!receiving) {
            return UpdatesListener.CONFIRMED_UPDATES_NONE;
        }
        for (var update : updates) {
            var updateId = update.updateId();
            if (updateId == null || updateId <= lastUpdateId) {
                continue;
            }
            lastUpdateId = updateId;
            var message = update.message();
            if (message == null || message.from() == null || message.from().id() == null
                    || message.from().id() != ownerId || message.chat() == null
                    || message.chat().type() != Chat.Type.Private || message.chat().id() == null) {
                continue;
            }
            String text = message.text();
            if (text == null || text.isBlank()) {
                continue;
            }
            long chatId = message.chat().id();
            if ("/start".equals(text.strip())) {
                replies.execute(() -> send(chatId, "Пришли сообщение, чтобы продолжить диалог с агентом."));
                continue;
            }
            try {
                tasks.submit(sessionId, text, AgentTaskService.Channel.TELEGRAM).result().whenCompleteAsync((answer, failure) ->
                        send(chatId, failure == null ? answer : failureMessage(failure)), replies);
            } catch (IllegalStateException ex) {
                replies.execute(() -> send(chatId, "Очередь агента сейчас недоступна. Попробуй ещё раз."));
            }
        }
        return lastUpdateId >= 0 ? lastUpdateId : UpdatesListener.CONFIRMED_UPDATES_NONE;
    }

    private static String failureMessage(Throwable failure) {
        Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
        if (cause instanceof LlmBudgetExceededException) {
            return "Бюджет LiteLLM исчерпан. Попробуй снова после его обновления.";
        }
        return "Агент не смог обработать запрос.";
    }

    public synchronized void stopReceiving() {
        if (receiving) {
            receiving = false;
            bot.removeGetUpdatesListener();
        }
    }

    private void send(long chatId, String text) {
        try {
            for (int start = 0; start < text.length();) {
                int end = Math.min(start + MAX_MESSAGE_LENGTH, text.length());
                if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
                var request = new SendMessage(chatId, text.substring(start, end));
                var response = bot.execute(request);
                var parameters = response.parameters();
                if (response.errorCode() == 429 && parameters != null) {
                    var retryAfter = parameters.retryAfter();
                    if (retryAfter != null && retryAfter >= 0 && retryAfter <= MAX_RETRY_WAIT_SECONDS) {
                        TimeUnit.SECONDS.sleep(retryAfter);
                        response = bot.execute(request);
                    }
                }
                if (!response.isOk()) {
                    LOGGER.warn("Telegram sendMessage failed with code {}.", response.errorCode());
                    return;
                }
                start = end;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            LOGGER.warn("Could not send a reply to Telegram.");
        }
    }

    @Override
    public void close() {
        stopReceiving();
        try {
            replies.close();
        } finally {
            bot.shutdown();
        }
    }
}
