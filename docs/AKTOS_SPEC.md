# Ақтөс / Aktos mascot specification

Ақтөс is Ortaq's friendly orange-and-white corgi, a roommate companion rather than a debt collector. [The official Ақтөс reference image](img/aktos-reference.jpg) is the visual source of truth. The owner generated this eight-pose sheet with Gemini and approved its use in the public Ortaq repository. Preserve the original file unchanged; derive future assets from it rather than replacing it. Do not invent a different dog. If a future asset contradicts the reference, review it with the owner before use. Sticker generation is independent of core bot release.

## Fixed identity and visual consistency

Keep the reference's honey-orange coat, a distinctive **white chest**, broad white forehead blaze and muzzle, large upright pink-inner ears, round dark eyes, dark maroon outline, short legs and small tail. The eight-pose sheet shows waving, happy, winking/thoughtful, sleeping, full, playful, mildly sad and surprised expressions; use these as continuity anchors for the remaining poses. Preserve the reference's specific orange shade, white blaze shape, ear color pattern, nose, tail visibility, outline thickness and proportions. Use one master model sheet: front, three-quarter and side views, color swatches and face/ear/chest details. Stickers should read at Telegram chat size; favor one clear gesture and expression, transparent background, tight but uncut silhouette, consistent line weight and lighting. Avoid costume changes that hide the chest or ears; simple props (teacup, bowl, shopping bag, game controller, moon) are allowed. Do not use a different breed, generic puppy image or inconsistent face between stickers.

## Pack inventory and event mapping

| No. | Sticker title | Pose / prop | Bot event, if enabled |
| --- | --- | --- | --- |
| 01 | Сәлем! | Wave, bright eyes | First greeting in a group or private start |
| 02 | Бақытты | Tail-wagging happy face | Occasional completed group activity |
| 03 | Ойлы | Head tilt | Optional help/choice prompt, never on every tap |
| 04 | Шаршадым | Gentle tired expression | Optional cooking rota humor, never guilt |
| 05 | Тоқпын | Satisfied after food | Optional food response after a ready event |
| 06 | Ойнайық! | Controller or playful pose | Play/FIFA invitation |
| 07 | Ренжідім | Mild pout | Rare opt-in reaction; never shame someone for debt |
| 08 | Ойбай! | Surprised ears/eyes | Rare surprising but harmless reaction |
| 09 | Ас дайын! | Bowl and inviting gesture | Confirmed food-ready event |
| 10 | Шайға кел! | Teacup | Tea invitation |
| 11 | Дүкенге барамын | Reusable shopping bag | Store invitation |
| 12 | Қайырлы түн | Sleepy beside moon | Optional night reminder |

Urgent attention uses a concise text/mention by default; if a sticker is explicitly enabled for urgent events, reuse `Ойбай!` at most once per event, never as the only alert. Expense/purchase confirmation uses short text by default; `Бақытты` may appear rarely and must not imply purchase verification or payment receipt. No sticker on every balance, debt, deadline, reminder or normal chat message. Each eligible event can produce one sticker. Separate events can produce consecutive stickers. A missing sticker ID must never fail the underlying bot action.

## Kazakh personality and copy

Ақтөс speaks as a warm, concise companion: informal `сен`, gentle invitations, no pressure, judgment or surveillance. Sample lines for localization keys: `Сәлем! Не істейміз?`, `Шай дайын, келесің бе?`, `Ас дайын! Келетіндер белгі берсін.`, `Дүкенге барамын. Не керек?`, `Ойнайық! Кім қосылады?`, `Қайырлы түн! Ертең көрісеміз.` Messages may use 0–2 emoji and one short sentence. Financial copy must stay factual: `Сен енгізген сатып алу сақталды.`; never `Ақтөс сатып алғаныңды растады` or similar claims. Store all static copy and sticker captions in `messages_kk.properties`, not Java literals.

## Asset preparation checklist

The [model sheet](img/aktos-model-sheet.png) shows the front, three-quarter and profile silhouettes, with detail studies of the face, inner ear and white chest. It retains the short legs, small upturned tail, warm coat, white blaze and toes, round eyes, and dark maroon outline from the official reference. The owner approved the model sheet on 2026-12-12. The [asset manifest](../assets/aktos/manifest.json) records the origin, checksums and generation prompt.

The [contact sheet](../assets/aktos/contact-sheet.png) shows the 12 poses at chat size on light and dark backgrounds. The manifest points to each transparent PNG source and exported WebP, and lists the emoji to select during upload.

The owner published [Ақтөс | Ortaq](https://t.me/addstickers/AktosOrtaq) through `@Stickers` on 2026-12-14. The public Telegram page resolves under the short name `AktosOrtaq`. The static exports meet the Telegram requirements checked on 2026-12-12. Each WebP has a 512 × 512 canvas, transparent padding, and a file size under 512 KB. The longest side of any static sticker must be 512 pixels. Telegram accepts PNG and WebP static artwork, associated with at least one emoji per sticker. [Telegram Stickers](https://core.telegram.org/stickers) · [Bot API InputSticker](https://core.telegram.org/bots/api#inputsticker)

To check existing exports with Python and Pillow installed, run `python assets/aktos/build_pack.py` from the repository root. Add `--build` to re-export the WebP files and regenerate the light and dark previews from the transparent sources.

1. Use the approved [original reference](img/aktos-reference.jpg) without altering it. Record its Gemini origin and the owner's public-repository approval in a nonsecret manifest. Create a separate master model sheet and obtain human visual approval before producing sticker assets.
2. Produce the 12 poses from the same master; use transparent source layers and a consistent canvas, palette, outline and chest/facial markings. Export a contact sheet for side-by-side review. Keep editable source files and a manifest mapping pose key to file and version.
3. **At implementation time**, verify the current official Telegram sticker documentation for static/animated/video formats, dimensions, file-size limits, color/transparency rules, emoji assignment, pack naming and upload method. These limits can change; do not hard-code unverified numbers from this planning document. Record the documentation URL and verification date in the manifest. Validate every export automatically against those rules and inspect it on light/dark chat backgrounds at actual displayed size.
4. Human creates/uploads the pack using Telegram's official sticker tooling/BotFather or an approved bot API method, chooses a pack name and emoji for each sticker, and records returned sticker `file_id`s in deployment configuration. Do not commit real bot token or private API response. Verify the pack in the **development** bot before production configuration.
5. Integration maps domain events to optional configured IDs. Use Telegram `sendSticker` through the existing client after the text/domain action succeeds, with per-event deduplication. If send fails, log only event type and safe error class, keep text usable and avoid retry storms. Recheck current Telegram API behavior before implementation.

## Bot configuration

The optional file ID settings are listed in [`.env.example`](../.env.example). Request `getStickerSet` with the credentials of the bot that will send the stickers and map its returned `file_id` values to the events below. IDs are specific to the bot. Verify delivery in the isolated development group before configuring production. [Telegram Bot API sticker lookup](https://core.telegram.org/bots/api#getstickerset) · [Telegram Bot API file reuse](https://core.telegram.org/bots/api#sending-files)

The bot supports the first greeting, the occasional help reaction, tea, confirmed food-ready, store and play announcements, and a configured night reminder. Set `AKTOS_STICKER_URGENT` explicitly to use the surprised pose after an urgent text announcement. The remaining poses are available in the pack for manual use. Group stickers are silent and each event gets one send attempt. Quiet hours suppress sticker sends. A missing or rejected sticker leaves the original text available.

## Acceptance and release boundary

The model sheet is approved, the 12 exports passed the local Telegram file checks, and the public pack has been published. On 2026-12-14, eight event mappings were configured for `@OrtaqDevTestBot`. The application greeting event sent a real silent sticker to `ortaq test` using the isolated H2 profile, and Telegram accepted it. The remaining live reaction cases are in the test matrix.

The owner approved enabling the eight reactions for `@OrtaqUiBot` on 2026-12-14. The production sticker IDs were resolved using that bot, Render deployed `3076ce4` with the new configuration, and `/health` returned 200 with one running instance. The previous polling instance was stopped before the configured instance began polling.
