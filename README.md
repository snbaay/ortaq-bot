# Ortaq

Ortaq is a Kazakh-language Telegram bot for roommates. Each group has its own ledger, cooking schedule, shared lists, and notification settings. Use `/start` to open the household's inline menu.

## Household workflows

- Enter a shared expense with `/shygyn` or build an itemized purchase in the product menu. A confirmed shared receipt adds one expense. A personal receipt stays in purchase history and leaves shared balances and reports unchanged.
- Use `/balans` and `/qaryz` to see balances and suggested transfers. A repayment enters the ledger after the recipient accepts it.
- View the cooking rota, swap today's turn, confirm who actually cooked, and revisit cooking history. Start tea, meal, shopping, play, urgent, or guest calls from the group menu.
- Keep a shopping list, notes, chores, payment deadlines, voluntary presence, and dinner votes. The household manager controls quiet hours and routine reminders. Members control their own private notification opt-in and presence.

## Commands

| Command | What it does |
| --- | --- |
| `/start` | Show a short introduction |
| `/komek` | Show command help |
| `/shygyn 630 су` | Add an expense explicitly |
| `/shygyn 3000 пицца @user` | Split among mentioned members and the payer |
| `/balans` | Show every member's net balance |
| `/qaryz` | Show transfers needed to settle balances |
| `/tolem Асан 500` | Request confirmation from the recipient. With two household members, the name is optional. |
| `/oshiru` or `/oshiru 12` | Undo your latest eligible entry or an eligible entry by ID |
| `/tarih` | Show the last 10 expenses and repayments |
| `/esep` or `/esep 9` | Show this month's or September's report |
| `/kezek` | Show today's cooks and the whole weekly schedule |
| `/kezek_qoyu дүйсенбі @user1 @user2` | Replace Monday's cooks; multiple weekday lines are accepted, `жексенбі: -` sets a day off |
| `/kezek_tazalau` | Clear the weekly cooking schedule |
| `/otkizu @user` | Hand your cooking turn to someone else for today only |
| `/dayyn` | Select the actual cooks and confirm that food is ready |
| `/tizim` or `/tizim сүт, нан` | Show or add shopping items |
| `/satyp 12` | Mark a shopping item as bought |
| `/jazba` or `/jazba text` | Show or add shared notes |
| `/jazba_oshiru 12` | Soft-delete a note you authored |
| `/is text` | Log a completed chore |
| `/ister` | Show the last 10 chores |
| `/songy сүзгі` | Find when a chore was last done |
| `/merzim` | Show payment deadlines and days left |
| `/merzim_qosu 5 150000 Жалдау` | Add a monthly deadline; use `-` for no amount |
| `/merzim_oshiru 12` | Remove a deadline you created |
| `/kim` | Choose a random household member |
| `/tandau a, b, c` | Choose one of 2–10 options |
| `/tiyn` | Flip a coin |

`/start` and `/komek` work in private chats. Household commands run in their group. Each roommate can register by sending `/start@YourBotUsername` in the group. Ordinary group messages, including `630 су`, do not create expenses.

## Architecture

```mermaid
flowchart LR
    Telegram -->|long polling| HomeTelegramBot
    HomeTelegramBot --> CommandRouter
    HomeTelegramBot --> CallbackRouter
    HomeTelegramBot --> InteractionReplyRouter
    CommandRouter --> Services
    CallbackRouter --> Services
    InteractionReplyRouter --> Services
    ScheduledJobs --> Services --> Database[(H2 / PostgreSQL)]
```

Pure Java classes handle parsing, splitting, and debt calculation. Spring services coordinate ledger transactions, persisted drafts, and notification delivery. Telegram inline buttons and prompt-bound replies carry the menu workflows.

## Stack

Java 21, Spring Boot 3.3.4, Spring Data JPA, TelegramBots 7.11.0 long polling, H2 for local development, PostgreSQL in production, Maven, JUnit 5, and AssertJ.

## Run locally on Windows

1. Install Java 21 and run `.\mvnw.cmd -q test` from the repository root. The ordinary test suite uses in-memory H2 and fake bot credentials.
2. Follow the [separate development bot setup](docs/ORTAQ_V2_RELEASE.md#separate-development-bot-and-h2-smoke-check-human-only) to enter the dev token in a private terminal and run the app with isolated H2. Use `http://localhost:8080/health` to confirm startup.
3. In a disposable Telegram group with the dev bot, use `/start@YourDevBotUsername` to open the menu.

The default `dev` profile uses file-based H2 at `./data/homebot`. The isolated Telegram test setup overrides that path. See [.env.example](.env.example) for bot variables and optional Ақтөс sticker settings.

| Variable | Required | Purpose |
| --- | --- | --- |
| `BOT_TOKEN` | Yes | Telegram bot token |
| `BOT_USERNAME` | Yes | Bot username without `@` |
| `SPRING_PROFILES_ACTIVE` | Docker default | The release image sets `prod` |
| `SPRING_DATASOURCE_URL` | Production | PostgreSQL JDBC URL with `sslmode=require` |
| `SPRING_DATASOURCE_USERNAME` | Production | PostgreSQL user |
| `SPRING_DATASOURCE_PASSWORD` | Production | PostgreSQL password |
| `PORT` | No | HTTP port, default `8080` |
| `ALLOWED_CHAT_IDS` | No | Comma-separated chat ID allowlist |

## Balances and debts

Each expense adds its full amount to the payer's balance and subtracts each participant's share. An accepted repayment uses the same ledger with one recipient. The `DebtCalculator` repeatedly pairs the person who owes the most with the person owed the most until the balances are settled. If A is owed 900 ₸ while B owes 600 ₸ and C owes 300 ₸, it suggests B → A for 600 ₸ and C → A for 300 ₸. Ties use member ID for repeatable results.

Money uses `BigDecimal` to preserve tiyn. Corrections preserve ledger rows for audit. Shared receipts appear once in monthly totals, and repayments and personal receipts stay outside those totals. Dates use `Asia/Almaty`. Routine reminders use persisted delivery records to suppress repeats after restart.

Cooking assignments repeat by weekday. A day can have any number of cooks, and no assignment means a day off. `/kezek_qoyu` replaces the days you list after validating every name. `/otkizu` records a replacement for one date. Cooking history records the scheduled cooks, actual cooks, and the person who confirmed the event.

## Release and deployment

Ortaq runs one Telegram long-polling instance per token. Flyway migrates the development H2 database and Hibernate validates the resulting schema. The production profile validates a separately migrated PostgreSQL schema with Flyway disabled at app startup.

See the [deployment guide](docs/DEPLOY.md) for the Render service, Neon configuration, and health checks. The [release guide](docs/ORTAQ_V2_RELEASE.md) and [test matrix](docs/ORTAQ_V2_TEST_MATRIX.md) track rehearsal, manual verification, and release sign-off.

The optional Ақтөс stickers use the [approved mascot model sheet](docs/img/aktos-model-sheet.png). See the [contact sheet](assets/aktos/contact-sheet.png) and [sticker configuration](docs/AKTOS_SPEC.md#bot-configuration).
