# Deploy Ortaq 2.0 on Neon and Render

The owner approves the release commit, database migration, and production cutover. Use the existing `ortaq-bot` service and Neon database. Rehearse first on an isolated sanitized PostgreSQL copy and with a separate development bot. [Release checklist](ORTAQ_V2_RELEASE.md#release-readiness-checklist)

## Check the deployment trigger first

The repository's [`render.yaml`](../render.yaml) describes one Docker web service on `dev` with `/health` as its health check. Its `autoDeployTrigger: commit` setting can deploy a push to the linked branch. Check the live service's **Settings → Auto-Deploy** and have the owner approve its release setting before publishing commits to that branch. For a controlled release, set auto-deploy to **Off** and keep any synchronized Blueprint consistent with that setting. [Render auto-deploy settings](https://render.com/docs/deploys#configuring-auto-deploys) · [Blueprint trigger reference](https://render.com/docs/blueprint-spec#autodeploytrigger)

## Configure the existing service

Set these values in the service's private environment. The Docker image starts with the `prod` profile and reads Render's `PORT`. The application stores durable data in PostgreSQL.

| Variable | Value |
| --- | --- |
| `BOT_TOKEN` | Token for the production bot |
| `BOT_USERNAME` | Production bot username without `@` |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://HOST/DB?sslmode=require` |
| `SPRING_DATASOURCE_USERNAME` | Neon database user |
| `SPRING_DATASOURCE_PASSWORD` | Neon database password |
| `ALLOWED_CHAT_IDS` | Optional comma-separated list of allowed chats |

Get the PostgreSQL connection settings from the existing Neon project and use TLS. Keep tokens and passwords in the service environment. Optional Ақтөс IDs must belong to the bot that sends them. [Neon connection security](https://neon.com/docs/connect/connect-securely) · [Ақтөс configuration](AKTOS_SPEC.md#bot-configuration)

## Rehearse the migration and cutover

1. Identify the candidate commit and confirm its CI run. Record an encrypted backup and verify a restore into a separate database. Compare legacy row IDs, counts, active expense and share totals, and member balances against the same snapshot.
2. Rehearse Flyway V1–V17 and Hibernate validation on the sanitized PostgreSQL copy. Then start the prior application artifact against the expanded staging schema to rehearse rollback. Record both outcomes in the release guide.
3. After the owner approves the production cutover, stop the previous polling process before starting the candidate with the same bot token. Render's normal deployment can overlap instances. Use the stop/start sequence verified in rehearsal. [Render deployment lifecycle](https://render.com/docs/deploys#zero-downtime-deploys)
4. Apply the owner-approved additive schema migration before the new production application starts. The `prod` profile uses Hibernate `ddl-auto=validate` with Flyway disabled at startup.
5. Deploy the approved commit to the existing Render service using **Manual Deploy → Deploy a specific commit**. Check `/health`, successful schema validation, and one polling process. [Render manual deploys](https://render.com/docs/deploys#manual-deploys)

## Verify and monitor

- Confirm HTTP 200 from `/health` and verify Telegram replies separately in the authorized test group. Check the menu, explicit expense entry, purchase confirmation, repayment acceptance, and cooking rota. Tag commands as `/start@YourBotUsername` if needed. These explicit commands and bot-prompt replies work with Telegram privacy mode enabled. Ordinary messages such as `630 су` do not add expenses. [Telegram group delivery rules](https://core.telegram.org/bots/faq#what-messages-will-my-bot-get)
- Compare post-migration record counts and ledger totals with the cutover snapshot before allowing new household writes. Watch startup errors, Telegram 409 responses, callback errors, and reminder deliveries through a full reminder cycle. Check the active Render plan's availability policy when scheduling that window. [Render health checks](https://render.com/docs/health-checks) · [Render free service limits](https://render.com/docs/free)
- If verification fails, stop the candidate poller and use the prior artifact tested in rehearsal. Preserve the additive schema and ledger. Follow the [rollback and reconciliation procedure](ORTAQ_V2_RELEASE.md#rollback-and-reconciliation) if data comparison fails.

For local Telegram testing, use the [independent dev bot and H2 setup](ORTAQ_V2_RELEASE.md#separate-development-bot-and-h2-smoke-check-human-only).
