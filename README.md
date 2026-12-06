# AI Agent

Ассистент на Java 25 и Spring Boot с собственным циклом вызова инструментов.

## Возможности

- CLI и Telegram с общей очередью задач и историей. История сохраняется в JSON и сжимается при достижении порога контекста.
- Чтение и редактирование файлов, дерево каталогов, поддержка `AGENTS.md` и `SKILL.md`.
- Подключение MCP-серверов по HTTP и запуск Linux `sh` и PowerShell 7 в Docker.
- Долговременная память в JSON с векторным поиском. Эмбеддинги генерирует Ollama.
- Чат, сжатие контекста и эмбеддинги проходят через LiteLLM. Шлюз учитывает токены и бюджеты. Приложение пишет структурированные логи и отправляет трассы OpenTelemetry в Jaeger.

## Требования

- Docker с Compose. Для локального запуска Java-приложения также нужны JDK 25 и Maven.
- `.env` в корне проекта с переменными `GROQ_API_KEY`, `LITELLM_MASTER_KEY`, `LITELLM_SALT_KEY` и `LITELLM_POSTGRES_PASSWORD`.
- Модель `qwen3-embedding:0.6b` в Ollama для долговременной памяти. Сервис Ollama поднимается через `docker compose up -d ollama`, модель загружается командой `docker compose exec ollama ollama pull qwen3-embedding:0.6b`.

## Запуск

### Docker

- **CLI** — `docker compose run --rm agent`.
- **Ключ LiteLLM** — `LITELLM_API_KEY` из `.env`, по умолчанию `LITELLM_MASTER_KEY`.
- **Данные** — история в `./data/sessions`, долговременная память в `./data/memory`. Рабочий каталог файловых инструментов внутри контейнера — `/workspace`.
- **Пересборка образа после изменений в `application.yaml`** — `docker compose build agent`.

### Локальный запуск

Инфраструктура запускается через `docker compose up -d`. Точка входа в IntelliJ IDEA — `io.github.makimma.Main`, рабочий каталог — корень проекта. В окружении Java-приложения требуется `LITELLM_API_KEY` со значением отдельного ключа LiteLLM или `LITELLM_MASTER_KEY`.

#### PowerShell

```powershell
mvn '-Dmaven.compiler.proc=full' compile dependency:build-classpath '-Dmdep.outputFile=target/runtime-classpath.txt' '-DincludeScope=runtime'
$agentClasspath = (Get-Content target/runtime-classpath.txt -Raw).Trim()
java -cp "target/classes;$agentClasspath" io.github.makimma.Main
```

Команда выхода из CLI — `/exit`. Панели доступны в [LiteLLM](http://localhost:4000/ui) и [Jaeger](http://localhost:16686).

## Дополнительные настройки локального запуска

- **Telegram** — `TELEGRAM_BOT_TOKEN` и `TELEGRAM_OWNER_ID` в окружении приложения, `agent.telegram.enabled: true` в конфигурации.
- **Память** — модель в Ollama и `agent.memory.enabled: true`.
- **Shell** — `agent.shell.enabled: true`.
- **MCP** — адреса серверов в `mcp.servers`.
