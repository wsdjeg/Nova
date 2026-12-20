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
- Session settings - edit title, provider, model, cwd, bridge integrations, and per-session reasoning effort on the fly
- Provider display names - `GET /providers` may expose a `display_name` per provider; the session list, the chat toolbar and the Provider spinner render it while the module name stays the value used by every request
- Per-session reasoning effort (`low` / `medium` / `high`, or Default to fall back to the provider's own setting), applied to the next request
- Account meters display - provider-reported rolling-window quota meters (e.g. 5h / 7d / 1m) and/or a pay-as-you-go account balance (e.g. `¥110.00` with granted / topped-up detail), with a manual refresh and a snapshot age hint, independent from Nova's own token usage numbers
- Automatic model selection - choosing a provider without a model lets the server pick that provider's first available model, so a session can be configured even while the model list is still loading
- Session-level token usage shown in the session list, the chat toolbar, and session settings (compact k/M units, plus cache hit ratio)
- Per-request token usage badge after each assistant reply (`↑in ↓out ⚡cache%`), including rounds that used tool calls
- Usage stats viewer - server-side totals grouped by provider / model, filterable by time window (all / 24h / 7d / 30d) and by provider / model, with a cache hit ratio per entry
- Paginated history loading with DiffUtil incremental updates
- In-session message search - toolbar search box with keyword matching and prev/next jump navigation between matches
- Stop and retry AI generation at any time
- Tool-call and tool-result message cards with collapsible JSON (collapsed view shows one line; expanded height adapts to content, compact 3dp padding and 1.2x line spacing)
- Thinking process card for reasoning models (`reasoning_content`) - parsed from stored messages and SSE deltas, rendered as its own card above the answer with a 2-line collapsed view, Markdown styling shared with AI answers, whole-header-row tap to expand / collapse, and long-press to copy
- Live thinking status - the card title switches between "thinking…" (model has produced reasoning but no answer text yet) and "thinking", and reasoning deltas arrive over the same SSE stream, so the thinking text streams in before the answer starts
- Date separators rendered as standalone divider nodes inside the message stream
- Error messages rendered as distinct cards
- UI-only notice messages (server hints such as API key rotation) rendered inline in the chat list, never sent to the model
- Clear session messages (smart `cleared_at` sorting)
- Offline voice input via Vosk with automatic fallback to system speech recognition
- Image upload to session working directory with multi-image batch selection and progress dialog
- Share content from other apps (images / text) with upload confirmation
- WeChat login - scan QR code in-app to connect your WeChat account; the entry lives in the account editor, so each account (each server) logs in separately
- Lark (Feishu) user authorization - the server hands back an `authorize_url`, the app opens it, and the `code` from the redirect is submitted back; also a per-account entry in the account editor
- Bridge (integration) settings per session
- Markdown rendering with syntax highlighting, tables, task lists, and strikethrough
- Per-line inline code backgrounds drawn via `LineBackgroundSpan` - a 3dp vertical gap keeps adjacent lines visually separate, with precise positioning inside tables, lists, and quote blocks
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
- Server runtime log viewer via the `/logs` API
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
| Theme mode | App settings | `System` / `Light` / `Dark` |
| Language | App settings | `System` / `English` / `Chinese` |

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
| Session settings | Chat -> menu -> **Settings** (title / provider / model / cwd / bridge / reasoning effort) |
| Reasoning effort | Session settings -> **Reasoning Effort** spinner (Default / Low / Medium / High) |
| Account meters | Session settings -> **Quota & Balance** card (rolling-window meters such as 5h / 7d / 1m and/or account balance + refresh button) |
| Pin / Unpin | Swipe right to pin, swipe left to unpin (or use session settings) |
| Delete session | Chat -> menu -> **Delete session** (or long-press in the list) |
| Clear session | Chat -> menu -> **Clear session** |
| Token usage | Shown in the session list, the chat toolbar, and session settings (compact k/M units) |
| Usage stats | Session list -> menu -> **Usage stats** |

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
| Preview in browser | Chat -> menu -> **Preview** |
| Copy message | Long-press a message -> **Copy** |
| Delete message | Long-press a message -> **Delete** |
| Select text | Long-press a message -> **Select text** (renders Markdown) |
| Expand / collapse thinking | Tap the thinking card's header row (or the expand hint at its bottom-right corner) |
| Copy thinking | Long-press the thinking card -> **Copy** (copies the raw reasoning text) |
| Slash commands | Type `/help` in the input box for available commands |
| Autocomplete skills | Type `/` at the start of the input box - a popup lists available skills; keep typing to filter by name / description, tap a row to insert `/skill_name ` |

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
| Upload image | Chat -> attach button -> select images -> confirm upload path -> upload |
| Batch upload | Select multiple images in the picker, all are uploaded with a progress dialog |
| Set upload directory | Session settings -> **Upload directory** (defaults to session cwd) |

Images are uploaded to the session's working directory on the server. The upload path can be
configured per session in session settings.

### Share

Nova registers as a share target. From other apps:

| Action | How |
| ------ | --- |
| Share image(s) | Gallery / Files -> Share -> select Nova -> confirm upload |
| Share text | Any app -> Share -> select Nova -> text is sent as a chat message |

The share screen shows a preview and confirmation dialog before sending.

### Voice input

When the input box is empty, the send button switches to a microphone icon.

| Engine | Description |
| ------ | ----------- |
| Vosk (default) | Offline Chinese small model, extracted from assets on first use |
| System speech | Automatic fallback when Vosk model is unavailable |

- Partial results are shown in real time while listening.
- Tap the wave icon to stop listening.
- Recognized text is appended to any existing input (supports continued dictation).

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
| `/session/:id/pin` | PUT | Pin / unpin a session |
| `/session/:id/stop` | POST | Stop AI generation |
| `/session/:id/clear` | POST | Clear session messages |
| `/session/:id/retry` | POST | Retry the last message |
| `/quota` | GET | Account meters snapshot per provider - quota windows + balance (supports `provider` / `refresh`) |
| `/session?id={session_id}` | GET | HTML preview page |
| `/messages?session={session_id}` | GET | Get messages (supports `since` / `limit` / `last`) |
| `/sessions/:id/stream` | GET | SSE stream of the session's in-progress (not yet persisted) reply |
| `/session/:id/messages/:index` | DELETE | Delete a single message |
| `/session/:id/search?q={query}` | GET | Search messages within a session |
| `/` | POST | Send a message |
| `/providers` | GET | List available providers |
| `/skills` | GET | List available skills (used for slash autocomplete) |
| `/usage-stats` | GET | Usage totals per provider / model (supports `hours` / `days` windows) |
| `/usage-stats` | DELETE | Clear all usage stats (total / hourly / daily layers) |
| `/trash` | GET | List deleted-session snapshots (bare array, same shape as `/sessions`) |
| `/trash/:target/restore` | POST | Restore a snapshot (`:target` = session id or trash file name) |
| `/trash/:target` | DELETE | Purge a snapshot permanently |
| `/session/:id/upload?path={dir}` | POST | Upload an image to the session working directory |
| `/session/:id/upload-dir` | GET / PUT | Get / set the upload directory |
| `/session/:id/bridge` | GET | List integrations bound to a session |
| `/session/:id/bridge/:platform` | PUT / DELETE | Bind / unbind an integration |
| `/weixin/login/status` | GET | Poll WeChat QR login status (first call starts the login flow) |
| `/weixin/credentials` | POST / DELETE | Write / clear WeChat credentials |
| `/lark/login/status` | GET | Poll Lark user authorization status (first call starts the flow, returns `authorize_url`) |
| `/lark/login/code` | POST | Submit the Lark authorization code from the redirect (`202` = accepted, exchange runs in background) |
| `/lark/credentials` | DELETE | Forget the stored Lark user authorization |
| `/logs` | GET / DELETE | Fetch / clear server runtime logs |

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

## Project structure

```
Nova/
├── app/src/main/java/net/wsdjeg/nova/
│   ├── SessionListActivity.java       # Session list (launcher, search, swipe actions)
│   ├── ChatActivity.java              # Chat screen (in-session search, skills popup, token usage)
│   ├── ChatUploadHelper.java          # Image upload helper (batch upload, progress)
│   ├── ChatVoiceHelper.java           # Voice recognition helper (Vosk + system fallback)
│   ├── SessionSettingsActivity.java   # Session settings (title / provider / model / cwd / bridge / reasoning effort / quota)
│   ├── SettingsActivity.java          # App settings (theme / language / session defaults)
│   ├── AccountManagerActivity.java    # Account list (connection probing, default / edit / delete)
│   ├── AccountEditActivity.java       # Account editor (+ per-account WeChat / Lark login entries)
│   ├── AboutActivity.java             # About + in-app update checker
│   ├── LogViewerActivity.java         # In-app log viewer (search, level filter, partial copy)
│   ├── LogAdapter.java                # Log viewer list adapter
│   ├── NovaLog.java                   # In-app logging system
│   ├── ServerLogActivity.java         # Server runtime log viewer (/logs API)
│   ├── ServerLogAdapter.java          # Server runtime log adapter
│   ├── UsageStatsActivity.java        # Usage stats viewer (window / provider / model filters)
│   ├── UsageStatsAdapter.java         # Usage stats list adapter
│   ├── TrashActivity.java             # Session trash (cross-account list, restore / purge)
│   ├── TrashAdapter.java              # Trash list adapter (snapshot label, account tag)
│   ├── TrashEntry.java                # Trash snapshot model (addressed by file name)
│   ├── ShareActivity.java             # Share target (image upload / text send)
│   ├── WeChatLoginActivity.java       # WeChat QR code login screen (per account, EXTRA_ACCOUNT_ID)
│   ├── LarkLoginActivity.java         # Lark user authorization screen (authorize_url + code, per account)
│   ├── api/                           # HTTP API modules (split from ApiClient, each under 500 lines)
│   │   ├── ApiConfig.java             # Per-account base URL / API key holder
│   │   ├── BridgeApi.java             # Bridge / integration endpoints
│   │   ├── ChatApi.java               # Send message (POST /)
│   │   ├── LarkApi.java               # Lark user authorization (status / code / credentials)
│   │   ├── MessageApi.java            # Message fetch, pagination, delete, in-session search
│   │   ├── ProviderApi.java           # Provider / skill list endpoints
│   │   ├── QuotaApi.java              # Account meters snapshot (GET /quota: meters + balance)
│   │   ├── ServerApi.java             # Server logs, connection test, HTML preview
│   │   ├── SessionActionApi.java      # Stop / clear / retry session actions
│   │   ├── SessionApi.java            # Session list / create / delete / detail
│   │   ├── SessionSettingsApi.java    # Title / provider / model / cwd / pin / reasoning updates
│   │   ├── StreamSubscription.java    # SSE subscription (GET /sessions/:id/stream, auto-reconnect)
│   │   ├── TrashApi.java              # Session trash (list / restore / purge)
│   │   ├── UploadApi.java             # Image upload + upload directory settings
│   │   ├── UsageStatsApi.java         # Usage stats query / clear
│   │   └── WeChatApi.java             # WeChat login status / credentials
│   ├── ApiClient.java                 # HTTP API facade (delegates to api/ modules)
│   ├── SessionManager.java            # Session persistence & drafts
│   ├── AccountManager.java            # Account persistence & import/export
│   ├── SettingsManager.java           # Settings & theme management
│   ├── Session.java                   # Session model (incl. reasoningEffort)
│   ├── Message.java                   # Message model (content / reasoning_content / tool calls)
│   ├── ChatMessage.java               # Chat message DTO (top-level)
│   ├── ChatStreamHelper.java          # SSE stream buffer for the current session (text + reasoning + tool calls)
│   ├── StreamEvent.java               # SSE frame DTO (snapshot / delta / tool_call / partial / done)
│   ├── StreamSnapshot.java            # SSE snapshot entry (in-progress session state, incl. reasoning)
│   ├── MessageUsage.java              # Per-request token usage model
│   ├── ToolCall.java                  # Tool call DTO (top-level)
│   ├── ToolCallFunction.java          # Tool call function DTO (top-level)
│   ├── ToolCallState.java             # Tool call state DTO (top-level)
│   ├── Provider.java                  # Provider DTO (top-level)
│   ├── ProviderQuota.java             # Account meters snapshot for one provider (top-level)
│   ├── QuotaMeter.java                # Single quota window ("5h 30%") (top-level)
│   ├── QuotaBalance.java              # Account balance ("¥110.00", currency symbol / available flag) (top-level)
│   ├── Skill.java                     # Skill DTO (top-level)
│   ├── UsageStats.java                # Usage stats aggregate model (provider -> model -> record)
│   ├── UsageRecord.java               # Single provider / model usage record
│   ├── Account.java                   # Account model
│   ├── WeChatLoginResult.java         # WeChat login result model
│   ├── LarkLoginResult.java           # Lark user authorization result model
│   ├── QRCodeUtils.java               # QR code generation (ZXing)
│   ├── SessionAdapter.java            # Session list adapter (swipe, pin)
│   ├── MessageAdapter.java            # Message adapter (DiffUtil, fingerprints, reasoning cards, usage badges)
│   ├── AccountAdapter.java            # Account list adapter (color bar, badges, row actions)
│   ├── SkillAdapter.java              # Skills autocomplete popup adapter
│   ├── ProviderLabelAdapter.java      # Provider spinner adapter (renders display_name, keeps module name)
│   ├── TagColorPicker.java            # Shared account tag color picker (five-color palette)
│   ├── VoskSpeechRecognizer.java      # Offline speech recognition
│   ├── MarkdownUtils.java             # Markdown preprocessing
│   ├── InlineCodeSpan.java            # Inline code styling (per-line backgrounds)
│   ├── PopupHelper.java               # Popup menu helper
│   ├── ToolContentScrollView.java     # Scrollable tool-call content
│   ├── TimeUtils.java                 # Time formatting
│   └── NovaApplication.java           # Application entry
├── app/src/main/res/
│   ├── layout/                        # 40 layout XMLs (incl. item_reasoning.xml, item_quota_meter.xml, item_quota_balance.xml)
│   ├── menu/                          # 11 menu XMLs
│   ├── drawable/                      # 71 drawable resources (incl. reasoning_bg.xml, quota_meter_progress.xml, ic_quota_wallet.xml)
│   ├── values/                        # colors, strings, themes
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
| Markdown | Markwon 4.6.2 (syntax-highlight, tables, tasklist, strikethrough, html) |
| Speech | Vosk Android 0.3.47 + JNA 5.13.0 |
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
- [x] Session search
- [x] In-session message search (toolbar search, prev/next jump)
- [x] Slash commands
- [x] Skills autocomplete (`/` popup with live filtering)
- [x] Long-press message for copy / delete
- [x] Text selection dialog with Markdown rendering
- [x] Image upload to session working directory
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
- [x] Server runtime log viewer (/logs API)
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
- [x] Streaming responses (SSE subscription of the in-progress reply)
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

