# Nova

Nova is the Android client for [chat.nvim](https://nvim.chat),
the Neovim AI chat plugin.
It connects to a chat.nvim HTTP Server and lets you continue
your AI conversations on the go - manage sessions, send messages,
browse tool-call results, upload images, share content, and more,
all from your phone.

> Nova does **not** talk to LLM APIs directly.
> A running chat.nvim HTTP Server is required as the backend.

![Platform](https://img.shields.io/badge/Platform-Android-green.svg)
![API](https://img.shields.io/badge/API-24%2B-brightgreen.svg)
![Java](https://img.shields.io/badge/Language-Java-orange.svg)
[![Build & Release](https://github.com/wsdjeg/Nova/actions/workflows/release.yml/badge.svg)](https://github.com/wsdjeg/Nova/actions/workflows/release.yml)
[![GitHub Release](https://img.shields.io/github/v/release/wsdjeg/Nova)](https://github.com/wsdjeg/Nova/releases)
[![GitHub Issues or Pull Requests](https://img.shields.io/github/issues/wsdjeg/Nova)](https://github.com/wsdjeg/Nova/issues)
[![GitHub License](https://img.shields.io/github/license/wsdjeg/Nova)](LICENSE)

<div align="center">

<table align="center">
  <tr>
    <th width="20%">Session List</th>
    <th width="20%">Chat</th>
    <th width="20%">Account List</th>
    <th width="20%">Edit Account</th>
    <th width="20%">About</th>
  </tr>
  <tr>
    <td width="20%" align="center"><img alt="session list" src="https://github.com/user-attachments/assets/71b50d8a-8d85-498e-a966-b324c5bd0b80" /></td>
    <td width="20%" align="center"><img alt="chat" src="https://github.com/user-attachments/assets/b05b7ddd-434c-4d7e-9c5f-4b1bb8e96f90" /></td>
    <td width="20%" align="center"><img alt="account list" src="https://github.com/user-attachments/assets/102dd9a0-ae93-45c5-88d6-32d716dc35ff" /></td>
    <td width="20%" align="center"><img alt="edit account" src="https://github.com/user-attachments/assets/a4f10477-b6eb-40c2-9ced-e2c298b8e69d" /></td>
    <td width="20%" align="center"><img alt="about" src="https://github.com/user-attachments/assets/422d42b7-6ed5-4f51-86f3-bb612a04999a" /></td>
  </tr>
</table>

</div>

<!-- vim-markdown-toc GFM -->

- [Features](#features)
- [Quick Start](#quick-start)
- [Configuration](#configuration)
- [Usage](#usage)
    - [Account management](#account-management)
    - [Session management](#session-management)
    - [Session trash](#session-trash)
    - [Chat](#chat)
    - [Usage stats](#usage-stats)
    - [Image upload](#image-upload)
    - [Share](#share)
    - [Voice input](#voice-input)
    - [WeChat login](#wechat-login)
    - [Lark login](#lark-login)
    - [App settings](#app-settings)
- [API](#api)
- [Project structure](#project-structure)
- [Tech stack](#tech-stack)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [Feedback](#feedback)
- [Credits](#credits)
- [License](#license)

<!-- vim-markdown-toc -->

## Features

- Multi-account management with per-account color tags (unified five-color palette) and connection testing
- Account rows with a color bar, "current" badge, live connection status badge (unknown / checking / connected / error), last-used time, and three inline actions (set current / edit / delete)
- Account import / export in JSON for easy migration across devices
- Session list with search, pin/unpin, swipe actions, and live session count
- Session trash - deleted sessions land in the server-side recycle bin; browse it across all accounts, restore a snapshot, or purge it permanently
- Session settings - edit title, provider, model, cwd, bridge integrations, upload directory, per-session reasoning effort and ASR engine on the fly
- Provider display names - `GET /providers` may expose a `display_name` per provider; the session list, the chat toolbar and the Provider spinner render it while the module name stays the value used by every request
- Per-session reasoning effort (`low` / `medium` / `high`, or Default to fall back to the provider's own setting), applied to the next request
- Per-session speech-recognition engine - `GET /asr` lists the engines the server has installed (only when it reports `engine_override: true`) and `PUT /session/:id/asr` stores the choice; "Follow server default" leaves the request without `?engine=`
- Account meters display - provider-reported rolling-window quota meters (e.g. 5h / 7d / 1m) and/or a pay-as-you-go account balance (e.g. `¥110.00` with granted / topped-up detail), with a manual refresh and a snapshot age hint, independent from Nova's own token usage numbers
- Automatic model selection - choosing a provider without a model lets the server pick that provider's first available model, so a session can be configured even while the model list is still loading
- Session-level token usage shown in the session list and session settings; the chat toolbar keeps it in the collapsible detail block (compact k/M units, plus cache hit ratio)
- Collapsible chat toolbar session info - the toolbar shows **only the title** by default; tapping the title row expands provider · model, cwd and token usage, tapping anywhere else collapses it again (no chevron)
- Per-request token usage badge after each assistant reply (`↑in ↓out ⚡cache%`), including rounds that used tool calls
- Usage stats viewer - server-side totals grouped by provider / model, filterable by time window (all / 24h / 7d / 30d) and by provider / model, with a cache hit ratio per entry
- Paginated history loading with DiffUtil incremental updates
- In-session message search - toolbar search box with keyword matching and prev/next jump navigation between matches
- Jump-to-previous-user-message FAB above the scroll-to-bottom FAB (keeps loading older pages when the loaded range has no user message yet)
- Stop and retry AI generation at any time
- Tool-call and tool-result message cards with collapsible JSON (collapsed view shows one line; expanded height adapts to content, compact 3dp padding and 1.2x line spacing)
- Thinking process card for reasoning models (`reasoning_content`) - parsed from stored messages and SSE deltas, rendered as its own card above the answer with a 2-line collapsed view, Markdown styling shared with AI answers, whole-header-row tap to expand / collapse, and long-press to copy
- Live thinking status - the card title switches between "thinking…" (model has produced reasoning but no answer text yet) and "thinking", and reasoning deltas arrive over the same SSE stream, so the thinking text streams in before the answer starts
- Date separators rendered as standalone divider nodes inside the message stream
- Error messages rendered as distinct cards
- UI-only notice messages (server hints such as API key rotation) rendered inline in the chat list, never sent to the model
- Clear session messages (smart `cleared_at` sorting)
- Server-side speech recognition - `POST /asr` uploads a recorded WAV (16kHz / mono / 16bit PCM captured by Nova) and gets the text back; a `404` (server predates `/asr`) silently falls back to local Vosk / system recognition, a `503` shows the server's error text
- Voice input mode setting - Auto (server first) / Server only / Local only, a client-side preference applied immediately without rebuilding the chat page
- Offline voice input via Vosk with automatic fallback to system speech recognition
- Continuous dictation - recognized text is normalized (CJK spacing / punctuation) and appended to the existing draft
- Image upload to the session working directory with multi-image batch selection and progress dialog
- Image attachments - uploaded paths stay as chips above the input row and travel with the message as `images: [{path}]`; a pure-image message has an empty `content`
- Bubble image thumbnails - assistant / user bubbles read pixels back from `GET /session/:id/file?path=` through a memory + disk cache with ETag revalidation; the file-name chip stays as placeholder and fallback, and tapping a thumbnail opens a full-screen preview
- Share content from other apps (images / text) with upload confirmation
- WeChat login - scan QR code in-app to connect your WeChat account; the entry lives in the account editor, so each account (each server) logs in separately
- Lark (Feishu) user authorization - the server hands back an `authorize_url`, the app opens it, and the `code` from the redirect is submitted back; also a per-account entry in the account editor
- Bridge (integration) settings per session
- Markdown rendering with syntax highlighting, tables, task lists, and strikethrough
- Per-line inline code backgrounds drawn via `LineBackgroundSpan` - rounded rect anchored to the baseline and the code text's own font metrics, so body text and table cells render identically regardless of `lineSpacingExtra`, with precise positioning inside tables, lists, and quote blocks
- Separate Markwon instances for user (blue-tinted code) and AI messages
- Slash commands (`/help`, `/sessions`, `/session`, `/set`, `/clear`, `/title`)
- Skills autocomplete - type `/` in the input box to browse and pick server-side skills, with live filtering by name / description and 5-minute list caching
- Long-press message for copy / delete with popup at touch point (server-acked error messages can be deleted too)
- Text selection dialog with Markdown rendering for long-press content
- Draft auto-save for unsent messages
- Browser session preview
- Smart scroll - pause auto-refresh while reading, restore position via stable-key anchors
- Content fingerprint to skip redundant Markdown re-binding
- In-app update checker with download and install dialog (supports dev builds via commit hash; dev builds ignore already-released stable versions)
- Multi-language support (Chinese / English / System)
- In-app log viewer with search, log-level filter, and partial copy
- Server runtime log viewer via the `/logs` API, with a per-account selector and incremental polling by line-number cursor (`after=` / `next` / `reset`)
- Dark / light / system theme modes
- Material Design UI with unified Material cards in session settings

## Quick Start

1. **Install chat.nvim** in Neovim and configure the HTTP Server.

   ```lua
   require('chat').setup({
     http = {
       host = '127.0.0.1',
       port = 7777,
       api_key = 'your-secret-key',  -- required to start the HTTP Server
     },
   })
   ```

2. **Download the APK** from the [PreRelease](https://github.com/wsdjeg/Nova/releases/tag/prerelease) page.

3. **Install** the APK on your Android device (Android 7.0+).

4. **Open Nova**, go to menu -> **Account management**, add an account with your
   server address (e.g. `http://192.168.1.100:7777`) and API key.

5. Tap **Test connection** to verify, then save. The session list will load automatically.

### Build from source

```bash
git clone https://github.com/wsdjeg/Nova.git
cd Nova
```

Open the project in Android Studio, let Gradle sync, then press **Run** (Shift + F10).

## Configuration

No configuration file is needed - everything is set up inside the app.

| Setting | Location | Description |
| ------- | -------- | ----------- |
| Server URL & API key | Account management | Per-account server address and key |
| WeChat login | Account management -> edit account | Stored on that account's server, so every account logs in separately |
| Lark login | Account management -> edit account | Lark user authorization, also stored on that account's server |
| Default provider / model | App settings | Used when creating a new session |
| Account tag color | App settings | Default color for new accounts (`auto` assigns by account ID) |
| Voice input mode | App settings | `Auto` (server first) / `Server only` / `Local only` |
| Theme mode | App settings | `System` / `Light` / `Dark` |
| Language | App settings | `System` / `English` / `Chinese` |
| Reasoning effort | Session settings | Per-session `low` / `medium` / `high` or Default (provider default) |
| ASR engine | Session settings | Per-session engine name, or Follow server default (`asr.engine`) |
| Upload directory | Session settings | Where image uploads land, relative to the session cwd |

## Usage

### Account management

| Action | How |
| ------ | --- |
| Add account | Account management -> FAB button -> fill in URL, API key, color -> Test -> Save |
| Set default | Tap the row, or tap the star button on the right of the row |
| Edit | Tap the pencil button, or long-press a row |
| Delete | Tap the trash button on the right of the row |
| WeChat login | Open the account (pencil) -> **WeChat login** |
| Lark login | Open the account (pencil) -> **Lark login** |
| Import | Account management -> menu -> **Import** (select a JSON file) |
| Export | Account management -> menu -> **Export** (saves a JSON file) |

Every row uses one uniform three-line layout (the current account looks exactly
like the others - it is only marked, never laid out differently):

| Part | Content |
| ---- | ------- |
| Left edge | 4dp color bar with the account's tag color (account color > global setting) |
| Line 1 | Account name + badge group: **current account** badge and **connection status** badge |
| Line 2 | Server URL |
| Line 3 | Last-used time (shown for every account, relative under 24h, `MM-dd` afterwards) |
| Right side | Three buttons - star (set as current; solid and disabled on the current account), pencil (edit), trash (delete) |

Connection status is probed by the page, not stored persistently: when the list
is loaded or changes, each account is tested once with `GET /sessions`
(`ServerApi#testConnection`) and the result is rendered into the badge -
checking / connected / error. An untouched account shows no badge at all, and
the badge group collapses so the name can use the full row width.

### Session management

| Action | How |
| ------ | --- |
| View sessions | Open the app - sessions are sorted by last message time, pinned first |
| Search | Tap the search icon in the session list toolbar |
| Create session | FAB button in the session list |
| Session settings | Chat -> menu -> **Settings** (title / provider / model / cwd / bridge / upload directory / reasoning effort / ASR engine) |
| Reasoning effort | Session settings -> **Reasoning Effort** spinner (Default / Low / Medium / High) |
| ASR engine | Session settings -> **Speech Recognition Engine** spinner (Follow server default / one entry per engine the server reports) |
| Account meters | Session settings -> **Quota & Balance** card (rolling-window meters such as 5h / 7d / 1m and/or account balance + refresh button) |
| Pin / Unpin | Swipe right to pin, swipe left to unpin (or use session settings) |
| Delete session | Chat -> menu -> **Delete session** (or long-press in the list) |
| Clear session | Chat -> menu -> **Clear session** |
| Token usage | Shown in the session list, in the chat toolbar's collapsible detail block, and in session settings (compact k/M units) |
| Usage stats | Session list -> menu -> **Usage stats** |
| Server logs | Session list -> menu -> **Server logs** (choose the account in the toolbar spinner) |

Selecting a provider in session settings resets the model list to that provider's models.
If the provider's model list has not finished loading on the server yet, the model field
shows a loading placeholder - saving is still allowed, and the server picks the provider's
first available model for you. The resolved model is read back afterwards, so the session
info always shows the model actually in use.

#### Reasoning effort

The Reasoning Effort spinner offers only three portable levels plus a fallback,
and maps one-to-one onto `PUT /session/:id/reasoning`:

| Spinner entry | Sent value | Effect |
| ------------- | ---------- | ------ |
| Default | JSON `null` | Clear the stored value so the request uses the provider's own default depth |
| Low | `"low"` | Ask the model to think briefly |
| Medium | `"medium"` | Balanced |
| High | `"high"` | Ask the model to think the longest |

The server stores the string verbatim and lets each provider map it to its own
`reasoning_effort`; levels a provider does not understand are silently ignored
instead of failing the request. The value is persisted locally per session
(`Session.reasoningEffort`, written by `SessionManager`) and is also read back
from the session detail and from the SSE snapshot, so the spinner always shows
what the server is actually using. A change is refused with `409` while the
session is generating - stop generation first.

#### ASR engine

The Speech Recognition Engine spinner is a **per-session** property stored on the
server (`Session.asrEngine` locally, `PUT /session/:id/asr` remotely). It only
decides which engine `POST /asr` asks for when Nova uploads audio - it does not
change whether Nova records at all (that is the client-side **Voice input mode**
in app settings).

| Spinner entry | Sent value | Effect |
| ------------- | ---------- | ------ |
| Follow server default | JSON `null` | Clear the value; the request carries no `?engine=` and the server's `asr.engine` decides |
| `<engine display name>` | `"name"` | The uploaded request carries `?engine=name` |

- The whole section is visible only when `GET /asr` reports `engine_override: true`.
  An older server (endpoint missing, `404`) or a server that ignores `?engine=`
  (`engine_override: false`) keeps the section hidden - a selector that would do
  nothing is not shown.
- Engine entries render through `ProviderLabelAdapter`, so the visible text is the
  engine's `display_name` (plus an "(unavailable)" suffix when `available: false`)
  while the value stays the module name that `POST /asr?engine=` expects.
- If the server reports an `asr_engine` that is no longer in the engine list
  (engine uninstalled), it is kept and appended to the spinner instead of being
  silently reset to default - saving without touching it therefore does not
  overwrite the stored value.
- `PUT /session/:id/asr` has no `409`: unlike reasoning effort, the ASR engine
  does not change an in-flight generation request, so it can be edited while the
  session is generating.
- The choice takes effect on the next voice upload; `ChatVoiceHelper` reads the
  session's `asrEngine` fresh on every upload.

#### Quota & Balance

Session settings also shows a **Quota & Balance** card. It is a completely
separate data source from Nova's token usage numbers: the provider itself
reports its account state, and Nova renders each meter as one row.

Two kinds of meter exist (matching the server's `chat.quota`), and a provider
may report one, the other, or both:

| Meter | Shape | Row |
| ----- | ----- | --- |
| Subscription windows | `meters: [{ label, percent }]` | one row per window the provider declares: window icon (clock for hour windows like `5h`, calendar for day / week / month windows like `7d` / `1m`), window label, horizontal meter, percentage |
| Account balance | `balance: { available, currency, total, granted?, topped_up? }` | wallet icon, `Account Balance`, right-aligned monospace amount (`¥110.00`), optional `Granted ¥100.00 · Topped up ¥10.00` detail line |

- The quota is fetched for the session's current provider: once when the page
  opens and again - forced - whenever the provider changes.
- The server polls the provider asynchronously, so the first response is often
  `refreshing: true` with no data yet. Nova retries shortly after (a small
  bounded number of attempts) instead of showing an empty card.
- The refresh button re-fetches with `refresh=true`, bypassing the server's 60s
  TTL. While a refresh is in flight, the button turns into a small progress
  ring.
- Next to the refresh button the card shows how old the snapshot is
  (`data from N seconds / minutes ago`). If the last fetch failed but an older
  snapshot exists, the values stay visible together with a stale-data hint
  instead of being wiped.
- A provider that does not report any meter (`supported: false`), and a server
  that does not implement the endpoint at all (404) hide the whole card - no
  error is shown, because that is a normal configuration, not a failure.
- Balance amounts are rendered exactly as the endpoint wrote them (`110.00`),
  never re-parsed, so trailing zeros survive and the monospace column stays
  put. Currency codes map to a symbol (`CNY ¥`, `USD $`, `EUR €`, `GBP £`,
  `JPY ¥`); an unknown currency falls back to the bare ISO code (`HKD 110.00`).
- `available: false` (DeepSeek's "calls are refused with 402") is forwarded
  rather than derived from the amount: the amount stays visible, turns the
  `error` color, and the detail line is replaced by a refusal hint.

### Session trash

Deleting a session moves it to the server-side recycle bin
(`GET /trash`), so an accidental delete is recoverable.

| Action | How |
| ------ | --- |
| Browse trash | Session list -> menu -> **Trash** |
| Restore snapshot | Tap the restore button on a row (or open the row and choose **Restore**) |
| Delete permanently | Tap the delete button on a row -> confirm |
| Refresh | Trash -> menu -> **Refresh** |

The recycler is part of the chat.nvim server: each server keeps its own
`trash` directory, and Nova aggregates all configured accounts into one list
(each row carries the account tag of the server it belongs to). Restoring a
snapshot writes the session back into the server side cache and loads it into
memory, so it reappears in `GET /sessions` right away - the server deliberately
does not open an editor window, because the request usually comes from a remote
client. Use `/restore <id>` inside Neovim to jump into it locally.

The same session can be deleted more than once, which leaves several snapshots
behind (`<id>.json`, `<id>~1.json`, …). All of them share one session id, so
Nova addresses each entry by its **file name** instead: the `~1` marker is
shown next to the title, and the full file name is listed in the entry dialog.
Error mapping follows the server: `404` the entry is gone, `409` a live session
with the same id already exists and the server refuses to overwrite it, `400`
the snapshot file exists but its content is unusable.

### Chat

| Action | How |
| ------ | --- |
| Send message | Type in the input box and tap send |
| Stop generation | Tap the stop button while AI is responding |
| Retry | Chat -> menu -> **Retry** |
| Refresh | Chat -> menu -> **Refresh** |
| Search in chat | Toolbar search box -> type a keyword -> jump between matches with prev / next |
| Load history | Scroll to the top - earlier messages load automatically |
| Jump to previous user message | Tap the up-arrow FAB above the scroll-to-bottom button (loads older pages if needed) |
| Expand / collapse session info | Tap the title row to expand; tap anywhere outside it to collapse |
| Preview in browser | Chat -> menu -> **Preview** |
| Copy message | Long-press a message -> **Copy** |
| Delete message | Long-press a message -> **Delete** |
| Select text | Long-press a message -> **Select text** (renders Markdown) |
| Expand / collapse thinking | Tap the thinking card's header row (or the expand hint at its bottom-right corner) |
| Copy thinking | Long-press the thinking card -> **Copy** (copies the raw reasoning text) |
| Slash commands | Type `/help` in the input box for available commands |
| Autocomplete skills | Type `/` at the start of the input box - a popup lists available skills; keep typing to filter by name / description, tap a row to insert `/skill_name ` |

#### Chat toolbar session info

The toolbar has one always-visible row that carries **only the session title**.
Everything else lives in a detail block behind a tap:

| Row | Content | Default |
| --- | ------- | ------- |
| Summary row | Session title | visible |
| Detail row 2 | provider · model | hidden |
| Detail row 3 | cwd path (raw, no prefix) | hidden |
| Detail row 4 | token usage + ⚡ cache-hit ratio | hidden (hidden anyway while total tokens = 0) |

- Tap the title row (anywhere on it) -> the detail block expands and the title
  switches from the theme's toolbar title appearance to 16sp bold.
- Tap anywhere outside the title row (message list, input box, send button) ->
  the detail block collapses and the title returns to the toolbar appearance.
  Collapsing happens on `ACTION_DOWN` without consuming the event, so tapping the
  input box collapses the block and focuses the input in one gesture.
- There is no chevron / toggle glyph; the only feedback is the detail block and
  the title size. Expand state is per screen (not persisted) and never triggers
  a refetch - values are kept up to date regardless of visibility.

#### Message actions & skills popup

The toolbar search box searches messages within the current session
(`GET /session/:id/search?q=`) and offers prev/next buttons to jump
between matches; the navigation icon turns into a cancel (X) button while searching.

The skills popup appears when the input starts with `/` and contains no space.
Full-width slash variants (`／`, `⁄`, `∕`) are normalized automatically, so
Chinese IME input works with slash commands and skill names too.
The skill list is fetched from the server (5-minute cache) and shows
loading / error / empty states inline.

Input starting with `/` is sent as a skill command and **never appended to the
message list**:

- No optimistic (pending) bubble is inserted. The server dispatches `/name` as
  a skill and stores no user message with that text, so a pending bubble could
  never be replaced by a server message - it would stay on screen forever.
- The send button does not switch to the stop state: a skill runs on the server
  queue without an LLM request, so there is nothing to cancel.
- Content-type skills (`/help`, unknown-command hints) still show up: the server
  appends an assistant message, which the 3-second auto refresh picks up.
- State-type skills (`/title`, `/model`, `/provider`, `/cwd`, `/pin`, `/retry`)
  stay completely silent - their state change is reflected in the toolbar
  (title / provider / model / cwd / message count) by the same auto refresh.

Each assistant reply carries a compact token badge showing that request's
consumption (`↑prompt ↓completion`, plus `⚡cache%` when the provider served part
of the prompt from its prefix cache). For rounds that used tool calls, the badge
is rendered after the tool-call list so every LLM request in the round is accounted for.

#### Thinking process

Reasoning models (DeepSeek-style `thinking`) return the model's internal
reasoning in a separate `reasoning_content` field instead of mixing it into
`content`. Nova keeps the two apart and renders the reasoning as its own card
placed above the answer:

- **Title tells the state.** While only reasoning has arrived and the answer is
  still empty, the title reads `🧠 思考中…` / `🧠 Thinking…`. As soon as answer
  text starts streaming - or once the message is persisted - it falls back to
  `🧠 思考过程` / `🧠 Thinking`.
- **Collapsed by default.** The card shows 2 visual lines; the expand hint
  (bottom-right) is only shown when the content actually overflows, so short
  thoughts never carry a dead control. The whole header row toggles too, so the
  tap target is not limited to a few characters of text.
- **Same Markdown styling as answers.** Reasoning text is rendered with the AI
  message's Markwon instance, so code blocks, lists, numbered steps, headings
  and quote blocks look exactly like the answer body. Collapsing switches
  `maxLines` / `ellipsize` instead of nesting a `ScrollView`, which keeps
  RecyclerView fling behaviour intact and gets folding right on the first frame.
- **Expand state survives refresh.** The fold state is stored per message under
  a stable key, so SSE updates and the periodic auto refresh never reset what
  you opened. Unchanged reasoning text is skipped by a content fingerprint,
  because `setMarkdown` re-parses the whole block on every bind.
- **No empty bubble.** When a message has reasoning but no answer text yet, the
  reasoning card is shown on its own and no placeholder bubble is drawn. The
  card shares the parent message's timestamp, so it does not add an extra date
  separator.
- **Copy works.** Long-pressing the card offers **Copy**, which copies the raw
  reasoning text (not the rendered Markdown).

Streaming follows the same pipeline as the answer: the `snapshot` frame seeds
the buffer, `delta` frames append `content` or `reasoning_content`, and `done`
carries the final text. A reconnect re-applies the snapshot, which is
authoritative, so partial reasoning is not duplicated.

#### Streaming replies (SSE)

In-progress replies are streamed from `GET /sessions/:id/stream`. The stream
carries text, reasoning, tool calls and the per-request usage; a `snapshot`
frame on (re)connect seeds the buffer authoritatively, `delta` frames append,
`done` finalizes.

When `done` reports `complete: true` the reply is persisted on the server, but
Nova still needs one round trip (`GET /sessions/:id` then `GET /messages?since=N`)
to pull the official message into the list. Dropping the streaming tail item at
that moment makes the reply blink away and come back, so the tail is **frozen**
instead: it keeps the same stable key, its text is replaced by the `done`
payload, it stops publishing updates, and it is released only when the history
message arrives (with a grace-timeout safety net). A `done` with
`complete: false` (aborted) is discarded immediately, since that partial text
never enters history.

### Usage stats

Session list -> menu -> **Usage stats** opens a server-side usage dashboard
(`GET /usage-stats`). The server keeps three aggregation layers (total / hourly /
daily), and the viewer picks the right one for the selected time window.

| Control | Effect |
| ------- | ------ |
| Window chips | All / last 24 hours / last 7 days / last 30 days |
| Provider spinner | Restrict to one provider, or keep **All** |
| Model spinner | Restrict to one model; options follow the selected provider |
| Refresh | Re-fetch the current window from the server |
| Clear | `DELETE /usage-stats` - wipes every layer after a confirmation dialog |

Each row shows the request count, total / prompt / completion tokens, and the
cache hit ratio (`cached_tokens / prompt_tokens`). The summary line aggregates
the currently filtered rows. Filtering is applied locally on the fetched data,
so switching provider or model does not hit the network again - only changing
the time window does.

### Image upload

| Action | How |
| ------ | --- |
| Upload image | Chat -> menu -> **Upload image** -> select images -> confirm upload path -> upload |
| Batch upload | Select multiple images in the picker, all are uploaded with a progress dialog |
| Remove a pending image | Tap the ✕ on its chip above the input row |
| Set upload directory | Session settings -> **Upload path** (defaults to the session cwd) |
| View a thumbnail full screen | Tap the thumbnail in a message bubble |

Images are uploaded to the session's working directory on the server
(`POST /session/:id/upload?path=`) and the returned `path` is what a message
references. The upload path can be configured per session in session settings.

How a picture travels:

1. Pick one or more images; each is uploaded and reports a relative `path`
   (e.g. `images/a.png`) plus the original local Uri.
2. The paths accumulate as chips in a row **above** the input row
   (`hs_attachments`, hidden when empty, so the input keeps its height). The send
   button refuses to send while an upload is still running.
3. Tapping send posts `images: [{ "path": "images/a.png" }]`; `content` may be
   empty for a pure-image message.
4. The server stores only references (`{path, media_type}`). The bubble draws a
   thumbnail by reading the bytes back from `GET /session/:id/file?path=` and
   keeps the file-name chip as placeholder / fallback, so a missing endpoint or
   deleted file still shows something readable. A pure-image message draws no
   empty text bubble.
5. Pending bubbles preview from the local Uri immediately (no round trip).
   Thumbnails are cached in memory (keyed by size, so a full-screen view does
   not evict a thumbnail) and on disk with ETag revalidation; a failed path is
   remembered for 60 seconds so scrolling does not re-request it on every bind.

### Share

Nova registers as a share target. From other apps:

| Action | How |
| ------ | --- |
| Share image(s) | Gallery / Files -> Share -> select Nova -> confirm upload |
| Share text | Any app -> Share -> select Nova -> text is sent as a chat message |

The share screen shows a preview and confirmation dialog before sending.

### Voice input

When the input box is empty, the send button switches to a microphone icon.

Voice input has two independent knobs:

| Knob | Where | Scope |
| ---- | ----- | ----- |
| **Voice input mode** | App settings | Client preference, account-independent, applied on the next tap |
| **ASR engine** | Session settings | Server-side per-session property (`asr_engine`) |

#### Voice input modes

| Mode | Behaviour |
| ---- | --------- |
| Auto (default) | Try the server first (`POST /asr`). If the server has no such endpoint (`404`), silently fall back to local recognition and remember that server, so later attempts go straight to local. If recording is impossible (no server address) fall back to local too |
| Server only | Only the server. The remembered `404` is ignored (one attempt is made), a `404` shows "this server has no speech recognition" instead of downgrading, and a missing configured server address shows an error |
| Local only | Only on-device recognition (Vosk offline model, else the system `RecognizerIntent`). The microphone is never used for upload and no audio leaves the phone |

The mode is read fresh on every voice tap, so changing it in app settings takes
effect immediately - no need to rebuild the chat page.

#### Server-side recognition (Auto / Server only)

- Nova records with its own `AudioRecord` (16 kHz / mono / 16-bit PCM) and wraps
  the samples into a WAV file; very short or empty captures (no samples at all)
  are never uploaded and show "No speech recognized".
- The recording stops automatically after 60 seconds and is uploaded right away.
- `POST /asr` returns `{ text, language, duration_ms, engine }`. The recognized
  text is normalized (CJK spacing, sentence punctuation) and appended to the
  existing draft, so continued dictation works the same as with Vosk.
- Response codes are surfaced as-is: `404` is "this server predates `/asr`"
  (handled by the mode rules above), `503` means no engine / model is available
  and the server's error text is shown verbatim, `400` unknown engine and other
  errors are reported as failures.
- If the session's `asrEngine` is no longer installed (server answers `400
  unknown engine`), Nova retries **once** with the same WAV and no `?engine=`
  (the server default) after showing a notice, instead of failing.
- Leaving the page (`onPause`) cancels listening and invalidates in-flight
  requests, so a late reply never rewrites the input box.

### WeChat login

Nova supports WeChat integration via in-app QR code login.

WeChat credentials are stored on the **server** behind the account, so the login
state is per account - two accounts never share a WeChat session. The entry
therefore lives in the account editor, not in the app settings, and the login
screen shows the account name in its toolbar so it is obvious which server is
being logged in.

| Action | How |
| ------ | --- |
| Start WeChat login | Account management -> edit the account (pencil) -> **WeChat login** |
| Scan QR code | The QR code is generated locally (ZXing) and displayed in-app |
| Check status | The app polls the server for login status automatically |
| Re-login | Account management -> edit the account -> **WeChat login** -> **Re-login** to clear credentials, then reconnect |

The entry is only available for an account that has already been saved: a brand
new account has no id and no stored server address yet. Save it first, then
re-open the account to log in.

### Lark login

Nova also supports Lark (Feishu) **user authorization**. Unlike WeChat, consent
happens on the Feishu site, so the server hands back an `authorize_url` instead of
a QR code and the authorization code travels back in a second request.

The authorization is stored on the **server** behind the account
(`lark_user.json`), so it is per account - the entry lives in the account editor
next to WeChat, never in the app settings. Clearing it only drops the user
identity: the bot keeps working because its `tenant_access_token` is generated
from `app_id` / `app_secret` in the server config.

| Action | How |
| ------ | --- |
| Start authorization | Account management -> edit the account (pencil) -> **Lark login** |
| Consent | Tap **Open authorization link** (or copy it), then approve on the Feishu site |
| Submit code | Tap **Submit code** and paste the `code` - or the whole redirect URL |
| Check status | The app polls `GET /lark/login/status` automatically until it settles |
| Re-authorize | **Re-authorize** clears the stored authorization and starts a new flow |

The link is valid for 5 minutes: an expired one is displayed as expired and the
next poll reissues a fresh URL. If the consent page reports `20029`, the server's
`redirect_uri` is not registered under *Security Settings → Redirect URLs* in the
Feishu admin console (default `https://localhost/callback`, overridable with
`integrations.lark.user.redirect_uri`).

### App settings

| Setting | Options |
| ------- | ------- |
| Theme | System / Light / Dark |
| Language | System / English / Chinese |
| Default provider | Fetched from the server |
| Default model | Depends on the selected provider; leave it empty (or keep the loading placeholder) to let the server auto-select the first available model |
| Account tag color | Auto (by account ID) or a fixed color from the unified five-color palette |
| Voice input mode | Auto (server first) / Server only (chat.nvim `/asr`) / Local only (Vosk / system) |

## API

Nova communicates with the [chat.nvim HTTP Server](https://nvim.chat/api/http/).
All requests are authenticated via the `X-API-Key` header.

| Endpoint | Method | Description |
| -------- | ------ | ----------- |
| `/sessions` | GET | List all sessions |
| `/sessions/:id` | GET | Get a single session |
| `/session/new` | POST | Create a session (omit `model` to auto-select the first available model) |
| `/session/:id` | DELETE | Delete a session |
| `/session/:id/title` | PUT | Update session title |
| `/session/:id/provider` | PUT | Update session provider (omit `model` to auto-select the first available model) |
| `/session/:id/model` | PUT | Update session model |
| `/session/:id/cwd` | PUT | Update session working directory |
| `/session/:id/reasoning` | PUT | Update session reasoning effort (`low` / `medium` / `high`, or `null` to clear) |
| `/session/:id/asr` | GET / PUT | Read / set the per-session ASR engine (`{ "asr_engine": "name" \| null }`) |
| `/session/:id/pin` | PUT | Pin / unpin a session |
| `/session/:id/stop` | POST | Stop AI generation |
| `/session/:id/clear` | POST | Clear session messages |
| `/session/:id/retry` | POST | Retry the last message |
| `/quota` | GET | Account meters snapshot per provider - quota windows + balance (supports `provider` / `refresh`) |
| `/session?id={session_id}` | GET | HTML preview page |
| `/messages?session={session_id}` | GET | Get messages (supports `since` / `limit` / `last`); each message carries `content`, `reasoning_content`, `tool_calls` and `images` |
| `/sessions/:id/stream` | GET | SSE stream of the session's in-progress (not yet persisted) reply |
| `/session/:id/messages/:index` | DELETE | Delete a single message |
| `/session/:id/search?q={query}` | GET | Search messages within a session (matches `content` and `reasoning_content`) |
| `/` | POST | Send a message (accepts `images: [{ path }]`; `content` may be empty) |
| `/providers` | GET | List available providers |
| `/skills` | GET | List available skills (used for slash autocomplete) |
| `/usage-stats` | GET | Usage totals per provider / model (supports `hours` / `days` windows) |
| `/usage-stats` | DELETE | Clear all usage stats (total / hourly / daily layers) |
| `/trash` | GET | List deleted-session snapshots (bare array, same shape as `/sessions`) |
| `/trash/:target/restore` | POST | Restore a snapshot (`:target` = session id or trash file name) |
| `/trash/:target` | DELETE | Purge a snapshot permanently |
| `/session/:id/upload?path={dir}` | POST | Upload an image to the session working directory (raw binary body) |
| `/session/:id/file?path={path}` | GET | Read a session file back (raw bytes + ETag; `If-None-Match` -> 304) |
| `/session/:id/upload-dir` | GET / PUT | Get / set the upload directory |
| `/session/:id/bridge` | GET | List integrations bound to a session |
| `/session/:id/bridge/:platform` | PUT / DELETE | Bind / unbind an integration |
| `/weixin/login/status` | GET | Poll WeChat QR login status (first call starts the login flow) |
| `/weixin/credentials` | POST / DELETE | Write / clear WeChat credentials |
| `/lark/login/status` | GET | Poll Lark user authorization status (first call starts the flow, returns `authorize_url`) |
| `/lark/login/code` | POST | Submit the Lark authorization code from the redirect (`202` = accepted, exchange runs in background) |
| `/lark/credentials` | DELETE | Forget the stored Lark user authorization |
| `/asr` | GET | Speech-recognition capability list (engines, default, `engine_override`, `max_bytes`, `default_language`) |
| `/asr` | POST | Server-side speech recognition: raw WAV body -> `{ text, language, duration_ms, engine }` (`?engine=` / `?language=`) |
| `/logs` | GET / DELETE | Fetch server runtime logs (incremental `after` cursor when `next` is present) / clear them |

Both `PUT /session/:id/provider` and `POST /session/new` accept an optional `model`.
When it is omitted, the server selects the provider's first available model and reports
the resolved value back in the response. Nova relies on this to configure a session
whose provider still has an empty model list (the list is loaded asynchronously on the
server), then reads the session back to display the model actually in use.

`PUT /session/:id/reasoning` takes `{ "reasoning_effort": "low" | "medium" | "high" | null }`.
Only those three portable levels are sent. Clearing the value has several equivalent
spellings on the server (`null`, empty string, `off` / `none` / `default`); Nova always
sends JSON `null`, which lets the provider fall back to its own default thinking depth.
The server stores the raw string and each provider decides whether to forward it as
`reasoning_effort` - unknown levels are silently ignored. Responses: `204` ok,
`400` malformed JSON or unknown level, `404` session missing, `409` session is currently
generating.

`GET/PUT /session/:id/asr` reads and stores the per-session ASR engine
(`{ "asr_engine": "baidu" | null }`, `204` / `400` unknown engine / `404` session
missing - no `409`). `GET /asr` describes the server's capability:

```json
{
  "engines": [
    { "name": "deepseek", "display_name": "DeepSeek", "available": true, "reason": null, "is_default": true },
    { "name": "baidu", "display_name": "Baidu", "available": false, "reason": "missing api key", "is_default": false }
  ],
  "default": "deepseek",
  "engine_override": true,
  "max_bytes": 26214400,
  "default_language": "zh"
}
```

`engine_override` is a capability flag: `false` (or a `404` from an older server)
means `?engine=` is ignored, and Nova hides the selector entirely. Only engine
names are exposed - `asr.model` never is (for `whisper_cpp` it is a file path).

`POST /asr` takes a raw WAV body (`Content-Type: audio/wav`) with optional
`?engine=` and `?language=zh|en`. Responses: `200` `{ text, language,
duration_ms, engine }` (`text: ""` is still a `200`), `400` empty / unparsable
audio or unknown engine / language, `401` bad key, `413` over the size limit,
`415` unsupported container, `503` engine or model unavailable. **`404` means
the endpoint does not exist** (an older server), which Nova treats as "fall back
to local recognition" rather than an error.

`GET /quota` returns per-provider account-meter snapshots. Two kinds of meter
share one endpoint: subscription allowance windows (`meters`) and a
pay-as-you-go account balance (`balance`). A provider may report one, the other,
or both - `supported` means "at least one":

```json
{
  "providers": {
    "anthropic": {
      "supported": true,
      "meters": [{ "label": "5h", "percent": 30 }, { "label": "7d", "percent": 12 }, { "label": "1m", "percent": 62 }],
      "label": "5h 30% · 7d 12% · 1m 62%",
      "age_ms": 12400,
      "refreshing": false,
      "failed": false
    },
    "deepseek": {
      "supported": true,
      "balance": {
        "available": true,
        "currency": "CNY",
        "total": "110.00",
        "granted": "100.00",
        "topped_up": "10.00"
      },
      "label": "¥110.00",
      "age_ms": 8200,
      "refreshing": false,
      "failed": false
    }
  }
}
```

Query parameters: `provider=<name>` restricts the response to one provider;
`refresh=true` bypasses the server's 60s cache. The upstream request is
asynchronous, so the first response is commonly `meters: null` with
`refreshing: true` and the client has to ask again shortly after. Nova maps
`supported: false` and a 404 from an older server to "hide the whole quota card"
rather than an error message. Each meter's `percent` is 0..100 and its direction
(used vs. remaining) is defined by the provider; Nova renders it as-is, matching
the pills shown in the Neovim statusline.

Balance amounts stay strings on purpose: the endpoint writes `"110.00"` and
Nova prints it verbatim, so trailing zeros survive and the monospace column does
not wobble when the value changes. `available` is forwarded rather than derived
from the amount - DeepSeek uses it to say "calls are refused with 402", a state
worth showing even while a topped-up amount is still printed. `refreshing`,
`failed` and `age_ms` are per provider, not per kind: both kinds are fetched
together, so one answer says whether anything is still loading.

Reasoning models expose a second text channel. `GET /messages` returns
`reasoning_content` on assistant messages (absent or empty for models that do not
reason), and the SSE frames carry the same field: `snapshot` holds the reasoning
produced so far, `delta` frames append reasoning increments, and `done` carries
the final text. An assistant message may therefore have reasoning but an empty
`content` while the model is still thinking - Nova keeps such a message visible
through its reasoning card instead of dropping it. `GET /session/:id/search`
matches against both `content` and `reasoning_content` (case-insensitive literal
substring), so a phrase that only appears in the thinking text still finds the
message.

Images are path references, never bytes. `POST /` accepts
`images: [{ "path": "images/a.png" }]` (the value an upload returned) and
requires at least one of `content` / `images`; a message read back has
`images: [{ "path": ..., "media_type": ... }]`. The bytes come from
`GET /session/:id/file?path=`: `200` raw bytes plus `Content-Type` /
`Content-Length` / `ETag` / `Last-Modified`, `400` missing path, `403` traversal
or outside `allowed_path`, `404` session or file gone, `413` over the size limit.
`If-None-Match` yields `304`, so an unchanged thumbnail is not downloaded again.

`GET /logs` is a cursor API: `after` is a **line number** in the raw runtime log
buffer, and every answer reports `total` / `next` (both the raw buffer size)
plus `reset: true` when the cursor was invalidated. Filters (`level`, `name`,
`tail`) narrow the returned lines but never move the cursor. `DELETE /logs`
clears the log and invalidates the cursor; Nova also resets its own cursor at
that point, since a log that grows past the old cursor after a clear would
otherwise silently lose the head of the new backlog. An older server that omits
`next` makes Nova fall back to full polling each round.

## Project structure

```
Nova/
├── app/src/main/java/net/wsdjeg/nova/
│   ├── SessionListActivity.java       # Session list (launcher, search, swipe actions)
│   ├── ChatActivity.java              # Chat screen (collapsible session info, in-session search, skills popup, attachments)
│   ├── ChatUploadHelper.java          # Image upload helper (batch, progress)
│   ├── ChatVoiceHelper.java           # Voice input helper (server ASR -> local Vosk / system fallback, modes)
│   ├── ChatVoiceRecorder.java         # Microphone capture -> WAV (POST /asr audio source)
│   ├── ChatStreamHelper.java          # SSE buffer for the in-progress reply (content + reasoning + tool calls)
│   ├── SessionImageLoader.java        # Bubble image loader (local Uri / file endpoint + memory & disk caches)
│   ├── VoiceTextNormalizer.java       # Voice text normalization (CJK spacing, sentence punctuation)
│   ├── SessionSettingsActivity.java   # Session settings (title / provider / model / cwd / bridge / reasoning effort / ASR engine / quota)
│   ├── SettingsActivity.java          # App settings (theme / language / session defaults / voice input mode)
│   ├── AccountManagerActivity.java    # Account list (connection probing, default / edit / delete)
│   ├── AccountEditActivity.java       # Account editor (+ per-account WeChat / Lark login entries)
│   ├── AboutActivity.java             # About + in-app update checker
│   ├── LogViewerActivity.java         # In-app log viewer (search, level filter, partial copy)
│   ├── ServerLogActivity.java         # Server runtime log viewer (/logs API, account selector, after cursor)
│   ├── UsageStatsActivity.java        # Usage stats viewer (window / provider / model filters)
│   ├── TrashActivity.java             # Session trash (cross-account list, restore / purge)
│   ├── ShareActivity.java             # Share target (image / text)
│   ├── WeChatLoginActivity.java       # WeChat QR code login screen (per account, EXTRA_ACCOUNT_ID)
│   ├── LarkLoginActivity.java         # Lark user authorization screen (authorize_url + code, per account)
│   ├── SessionManager.java            # Session persistence (incl. reasoning_effort / asr_engine)
│   ├── AccountManager.java            # Account persistence & import/export
│   ├── SettingsManager.java           # Settings management (theme, language, voice input mode, provider display names)
│   ├── Session.java                   # Session model (incl. reasoningEffort / asrEngine)
│   ├── Message.java                   # Message model (content / reasoning_content / tool calls / images)
│   ├── ChatMessage.java               # Chat message DTO
│   ├── ImageRef.java                  # Image reference DTO (path / media_type; local paths only)
│   ├── MessageUsage.java              # Per-request token usage model
│   ├── StreamEvent.java               # SSE frame DTO (snapshot / delta / tool_call / partial / done)
│   ├── StreamSnapshot.java            # SSE snapshot entry (in-progress state, incl. reasoning / reasoning_effort)
│   ├── ToolCall.java                  # Tool call DTO
│   ├── ToolCallFunction.java          # Tool call function DTO
│   ├── ToolCallState.java             # Tool call state DTO
│   ├── Provider.java                  # Provider DTO (name / displayName / models)
│   ├── ProviderQuota.java             # Account meters snapshot for one provider
│   ├── QuotaMeter.java                # Single quota window ("5h 30%")
│   ├── QuotaBalance.java              # Account balance ("¥110.00", currency symbol / available flag)
│   ├── AsrCapabilities.java           # GET /asr capability snapshot (engines + default + engine_override)
│   ├── AsrEngine.java                 # One ASR engine entry (name / displayName / available / reason / isDefault)
│   ├── AsrResult.java                 # POST /asr result (text / language / durationMs / engine)
│   ├── Skill.java                     # Skill DTO
│   ├── UsageStats.java                # Usage stats aggregate model
│   ├── UsageRecord.java               # Single provider / model usage record
│   ├── LogsPage.java                  # GET /logs answer (logs + total / next cursor + reset)
│   ├── TrashEntry.java                # Trash snapshot model (addressed by file name)
│   ├── Account.java                   # Account model
│   ├── WeChatLoginResult.java         # WeChat login result model
│   ├── LarkLoginResult.java           # Lark user authorization result model
│   ├── ApiClient.java                 # HTTP API facade (delegates to api/ modules)
│   ├── api/                           # HTTP API modules (split from ApiClient, each under 500 lines)
│   │   ├── ApiConfig.java             # Per-account base URL / API key holder
│   │   ├── AsrApi.java                # Server speech recognition (POST /asr + GET /asr engines)
│   │   ├── BridgeApi.java             # Bridge / integration endpoints
│   │   ├── ChatApi.java               # Send message (POST /, incl. images)
│   │   ├── FileApi.java               # Session file read (GET /session/:id/file, blocking, ETag)
│   │   ├── LarkApi.java               # Lark user authorization (status / code / credentials)
│   │   ├── MessageApi.java            # Message fetch / pagination / delete / search
│   │   ├── ProviderApi.java           # Provider / skill list endpoints
│   │   ├── QuotaApi.java              # Account meters snapshot (GET /quota: meters + balance)
│   │   ├── ServerApi.java             # Server logs (after cursor) / connection test / HTML preview
│   │   ├── SessionActionApi.java      # Stop / clear / retry session actions
│   │   ├── SessionApi.java            # Session list / create / delete / detail
│   │   ├── SessionSettingsApi.java    # Title / provider / model / cwd / pin / reasoning / asr updates
│   │   ├── StreamSubscription.java    # SSE subscription (GET /sessions/:id/stream, auto-reconnect)
│   │   ├── TrashApi.java              # Session trash (list / restore / purge)
│   │   ├── UploadApi.java             # Image upload + upload directory settings
│   │   ├── UsageStatsApi.java         # Usage stats query / clear
│   │   └── WeChatApi.java             # WeChat login status / credentials
│   ├── SessionAdapter.java            # Session list adapter (swipe, pin)
│   ├── MessageAdapter.java            # Message adapter (DiffUtil, fingerprints, reasoning cards, usage badges, image thumbs)
│   ├── AccountAdapter.java            # Account list adapter (color bar, badges, row actions)
│   ├── SkillAdapter.java              # Skills autocomplete popup adapter
│   ├── LogAdapter.java                # Log viewer list adapter
│   ├── ServerLogAdapter.java          # Server runtime log adapter
│   ├── UsageStatsAdapter.java         # Usage stats list adapter
│   ├── TrashAdapter.java              # Trash list adapter
│   ├── ProviderLabelAdapter.java      # Label-rendering spinner adapter (display_name, keeps module name)
│   ├── QRCodeUtils.java               # QR code generation (ZXing)
│   ├── VoskSpeechRecognizer.java      # Offline speech recognition
│   ├── MarkdownUtils.java             # Markdown preprocessing
│   ├── InlineCodeSpan.java            # Inline code styling (per-line backgrounds)
│   ├── NovaSyntaxHighlight.java       # Code block syntax highlighting (Markwon SyntaxHighlight impl)
│   ├── SyntaxLanguages.java           # Per-language lexical rules for code blocks
│   ├── TagColorPicker.java            # Shared account tag color picker (five-color palette)
│   ├── PopupHelper.java               # Popup menu helper
│   ├── ToolContentScrollView.java     # Scrollable tool-call content
│   ├── TimeUtils.java                 # Time formatting
│   ├── NovaLog.java                   # In-app logging system
│   └── NovaApplication.java           # Application entry
├── app/src/main/res/
│   ├── layout/                        # 41 layout XMLs (incl. item_reasoning.xml, item_quota_meter.xml, item_quota_balance.xml)
│   ├── menu/                          # 11 menu XMLs
│   ├── drawable/                      # 78 drawable resources (incl. reasoning_bg.xml, ic_quota_wallet.xml, image_ref_*_bg.xml)
│   ├── values/                        # colors, strings (strings.xml, strings_asr.xml, strings_lark.xml, strings_trash.xml), themes
│   ├── values-en/                     # English string resources
│   ├── values-night/                  # dark theme overrides
│   └── xml/                           # backup rules, file paths
├── app/build.gradle                   # App-level build config
├── .github/workflows/release.yml      # CI/CD (build, prerelease, release)
├── AGENTS.md                          # Development guide
├── CHANGELOG.md                       # Changelog
└── README.md
```

## Tech stack

| Technology | Detail |
| ---------- | ------ |
| Language | Java |
| Min SDK | Android 7.0 (API 24) |
| Target SDK | Android 14 (API 34) |
| UI | AppCompat + Material Design + ConstraintLayout |
| Lists | RecyclerView + DiffUtil |
| Networking | OkHttp 4.12.0 |
| Markdown | Markwon 4.6.2 (core, tables, tasklist, strikethrough, html) + in-app code block syntax highlighting |
| Speech | Vosk Android 0.3.47 + JNA 5.13.0, plus `AudioRecord` capture for server ASR |
| QR Code | ZXing Core 3.5.3 (local QR code generation) |
| JSON | org.json |
| NDK ABI | armeabi-v7a, arm64-v8a, x86_64, x86 |

## Roadmap

- [x] Multi-session management
- [x] Multi-account with import / export
- [x] Session settings (provider / model / cwd / title / bridge)
- [x] Dark / light / system themes
- [x] Color tags for accounts
- [x] Paginated history loading
- [x] Draft auto-save
- [x] Stop / retry generation
- [x] Tool-call and tool-result display
- [x] Error message cards
- [x] Session pin / unpin with swipe
- [x] Clear session with `cleared_at` sorting
- [x] DiffUtil incremental updates
- [x] Scroll position anchors
- [x] Smart scroll (pause while reading)
- [x] Voice input (Vosk + system fallback)
- [x] Server-side speech recognition (`POST /asr`) with local fallback
- [x] Voice input mode setting (auto / server only / local only)
- [x] Per-session ASR engine selection (`GET /asr`, `PUT /session/:id/asr`)
- [x] Session search
- [x] In-session message search (toolbar search, prev/next jump)
- [x] Jump to previous user message FAB
- [x] Collapsible chat toolbar session info (title only by default)
- [x] Slash commands
- [x] Skills autocomplete (`/` popup with live filtering)
- [x] Long-press message for copy / delete
- [x] Text selection dialog with Markdown rendering
- [x] Image upload to session working directory
- [x] Image attachments sent with messages (`POST /` `images`)
- [x] Bubble image thumbnails (`GET /session/:id/file`, memory + disk cache, ETag)
- [x] Share from other apps (images / text)
- [x] WeChat login (in-app QR code, per account)
- [x] Lark (Feishu) user authorization (`authorize_url` + code submission, per account)
- [x] Bridge (integration) settings
- [x] Per-session reasoning effort (low / medium / high, Default falls back to the provider)
- [x] Provider account meters display (rolling-window quota meters such as 5h / 7d / 1m and/or account balance with manual refresh and snapshot age)
- [x] Account rows with connection status badges and inline actions (set current / edit / delete)
- [x] Auto model selection when a provider is set without a model
- [x] In-app update checker
- [x] Multi-language support (Chinese / English)
- [x] In-app log viewer (search / level filter / partial copy)
- [x] Server runtime log viewer (`/logs` API, account selector, `after` cursor polling)
- [x] Session-level token usage display (session list / chat toolbar / session settings)
- [x] Per-request token usage badge (including tool-call rounds)
- [x] Usage stats viewer (time window + provider / model filter, clear stats)
- [x] Session trash (cross-account list, restore / purge snapshots by file name)
- [x] Date separators in message stream
- [x] Unified five-color account tag palette
- [x] Adaptive tool-card height (no fixed 10-line expanded view)
- [x] Per-line inline code backgrounds (3dp gap, table / list / quote aware)
- [x] UI-only notice messages in the chat list
- [x] Thinking process card (`reasoning_content` card, collapsible, Markdown rendered)
- [x] Live thinking stream (reasoning deltas before the answer text, "thinking…" status)
- [x] Streaming responses (SSE subscription of the in-progress reply, frozen tail on `done`)
- [ ] Enhanced table rendering

## Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit with conventional commits (`feat:`, `fix:`, `refactor:`, `docs:`, `chore:`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

See [AGENTS.md](AGENTS.md) for detailed development guidelines.

## Feedback

If you encounter any bugs or have suggestions, please file an issue in the
[issue tracker](https://github.com/wsdjeg/Nova/issues).

## Credits

- [chat.nvim](https://github.com/wsdjeg/chat.nvim) - the Neovim AI chat plugin
- [Vosk](https://alphacephei.com/vosk/) - offline speech recognition
- [Markwon](https://github.com/noties/markwon) - Android Markdown library
- [ZXing](https://github.com/zxing/zxing) - QR code generation

## License

Licensed under [GPL-3.0](LICENSE).

