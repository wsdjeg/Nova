<div align="center">

# Nova

**Your AI conversations, everywhere.**

An **Android** and **desktop** (Windows / macOS / Linux) client for
[chat.nvim](https://nvim.chat), the Neovim AI chat plugin. Continue your AI
sessions away from the keyboard - on your phone or on your computer.

[![Platform](https://img.shields.io/badge/Platform-Android%20%7C%20Desktop-green.svg)](https://nvim.chat)
[![Android](https://img.shields.io/badge/Android-7.0%2B-brightgreen.svg)](https://developer.android.com/about/versions/nougat)
[![Desktop](https://img.shields.io/badge/Desktop-Windows%20%7C%20macOS%20%7C%20Linux-blue.svg)](#desktop-client)
[![Language](https://img.shields.io/badge/Language-Java-orange.svg)](https://www.java.com)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

[![Build & Release](https://github.com/wsdjeg/Nova/actions/workflows/release.yml/badge.svg)](https://github.com/wsdjeg/Nova/actions/workflows/release.yml)
[![GitHub Release](https://img.shields.io/github/v/release/wsdjeg/Nova)](https://github.com/wsdjeg/Nova/releases)
[![GitHub Issues or Pull Requests](https://img.shields.io/github/issues/wsdjeg/Nova)](https://github.com/wsdjeg/Nova/issues)

<br />

<img src="https://github.com/user-attachments/assets/4bddb3fe-afbb-43c9-a565-ce6d727c22b8" alt="Nova" width="600" />

</div>

> **Nova never talks to an LLM API.** It is a pure client: a running
> [chat.nvim](https://github.com/wsdjeg/chat.nvim) HTTP Server is the backend and
> owns the providers, the API keys, the tools and the MCP servers.

<!-- vim-markdown-toc GFM -->

- [Why Nova?](#why-nova)
    - [AI Chat Experience](#ai-chat-experience)
    - [Session Management](#session-management)
    - [Multi-account Management](#multi-account-management)
    - [Voice Input](#voice-input)
    - [Images & Sharing](#images--sharing)
    - [Integrations](#integrations)
    - [Usage & Monitoring](#usage--monitoring)
- [Architecture](#architecture)
- [Quick Start](#quick-start)
    - [Requirements](#requirements)
    - [Configure the chat.nvim HTTP Server](#configure-the-chatnvim-http-server)
    - [Install Nova](#install-nova)
    - [Connect to chat.nvim](#connect-to-chatnvim)
- [Usage](#usage)
    - [Accounts](#accounts)
    - [Sessions](#sessions)
    - [Reasoning effort](#reasoning-effort)
    - [ASR engine](#asr-engine)
    - [Quota & Balance](#quota--balance)
    - [Session trash](#session-trash)
    - [Chat](#chat)
    - [Chat toolbar session info](#chat-toolbar-session-info)
    - [Message actions & skills popup](#message-actions--skills-popup)
    - [Thinking process](#thinking-process)
    - [Streaming replies](#streaming-replies)
    - [Usage stats](#usage-stats)
    - [Image upload](#image-upload)
    - [Share](#share)
    - [Voice input](#voice-input-1)
    - [WeChat login](#wechat-login)
    - [Lark login](#lark-login)
    - [App settings](#app-settings)
- [Desktop client](#desktop-client)
- [Build from source](#build-from-source)
- [Tech stack](#tech-stack)
- [Contributing](#contributing)
- [Feedback](#feedback)
- [Credits](#credits)
- [License](#license)

<!-- vim-markdown-toc -->

## Why Nova?

- **Your chats live in Neovim, not on your phone.** Nova is a remote control for
  the sessions your chat.nvim server already keeps - the same history, the same
  context, the same tools.
- **No API keys on the device.** Provider credentials stay on the server; Nova
  only stores the server URL and its `X-API-Key`.
- **Full fidelity, not a chat toy.** Reasoning cards, tool-call cards, Markdown
  with syntax highlighting, per-request token usage and cache-hit ratios - the
  parts of an AI session that usually get lost on mobile.
- **Multiple servers in one app.** Home, laptop, work laptop: every chat.nvim
  instance is an account with its own color tag, health badge and meters.
- **Works offline-ish.** Voice input falls back to on-device Vosk when the server
  has no `/asr`; images and history are cached locally.

## Features

### AI Chat Experience

- Streaming replies over SSE - text, reasoning, tool calls and per-request usage
  arrive live, with automatic reconnect and snapshot re-sync
- **Thinking cards** for reasoning models (`reasoning_content`), rendered above
  the answer with the same Markdown styling, a live `thinking…` state,
  expand/collapse and long-press copy
- **Tool-call and tool-result cards** with collapsible JSON, rendered in-round
  together with a per-request token badge (`↑in ↓out ⚡cache%`)
- Rich Markdown: syntax-highlighted code blocks, tables, task lists,
  strikethrough, per-line inline code backgrounds, and separate palettes for
  user and AI bubbles
- In-session search with prev/next jumping, stop / retry / clear generation,
  copy / delete / select-text message actions, and slash commands with skill
  autocomplete

### Session Management

- Session list sorted by last message time (pinned first) with search, swipe
  actions and a live session count
- Session settings on the fly: title, provider, model, cwd, bridge, upload
  directory, reasoning effort and ASR engine
- Server-side **session trash** across all accounts - browse deleted sessions,
  restore a snapshot, or purge it permanently
- Paginated history loading with smart scrolling: reading pauses auto-refresh
  and your position is restored through stable-key anchors
- Per-session token usage in the session list, the collapsible chat toolbar and
  the settings page

### Multi-account Management

- Unlimited chat.nvim accounts, each with a color tag, a live connection-status
  badge and a last-used time; JSON import / export for device migration
- Per-account **meters**: provider-reported subscription windows (e.g.
  `5h · 7d · 1m`) and/or a pay-as-you-go balance (e.g. `¥110.00` with
  granted / topped-up detail), independent from Nova's own token counters
- Provider `display_name` rendering everywhere while the module name stays the
  value sent to the server
- Automatic model selection - pick a provider and let the server pick its first
  available model, so a session stays configurable while the model list loads

### Voice Input

- Three modes: **Auto** (server first), **Server only**, **Local only** - a
  client-side preference applied on the very next tap
- **Server ASR**: Nova records a 16 kHz / mono / 16-bit WAV and uploads it to
  `POST /asr`; a `404` from an older server silently falls back to local
- **Offline recognition** through Vosk, with the system `RecognizerIntent` as
  the last resort
- Per-session **ASR engine** selection for servers that expose
  `engine_override: true`
- Continuous dictation - recognized text is normalized (CJK spacing,
  punctuation) and appended to the existing draft

### Images & Sharing

- Batch image upload into the session working directory with a progress dialog;
  attach several images to one message
- Attachments collect as chips above the input row and travel as
  `images: [{path}]`; a pure-image message is valid with empty `content`
- Bubble **thumbnails** read the bytes back from `GET /session/:id/file`,
  memory + disk cached with ETag revalidation, and open full screen on tap; the
  file-name chip remains as placeholder and fallback
- Nova registers as a **share target** - send images or text from any other app

### Integrations

- **WeChat login** by in-app QR code, per account (credentials live on the
  server behind that account)
- **Lark (Feishu) user authorization** through the server's `authorize_url` and
  redirect `code`, also per account
- Per-session **bridge** configuration (WeChat / Lark / other platforms)
- **Browser preview** of a session

### Usage & Monitoring

- **Usage stats** dashboard: totals grouped by provider / model, filterable by
  time window (`all` / `24h` / `7d` / `30d`), with a cache-hit ratio per entry
- **Server runtime logs** via `/logs`, incrementally polled by line-number
  cursor with a per-account selector
- **In-app log viewer** with search, log-level filter and partial copy
- **Update checker** with download dialog, dev builds included

## Architecture

```mermaid
flowchart LR
    subgraph phone["Android phone"]
        N["<b>Nova</b><br/>Android client<br/>Java · OkHttp"]
    end

    subgraph host["Your machine"]
        S["<b>chat.nvim</b><br/>HTTP Server · Neovim"]
    end

    subgraph backend["Backend capabilities"]
        P["AI providers"]
        T["Tools / MCP servers"]
        B["Bridges<br/>WeChat · Lark"]
        Q["Quota meters"]
    end

    N -- "HTTP + SSE<br/>X-API-Key" --> S
    S --> P
    S --> T
    S --> B
    S -. "GET /quota" .-> Q
```

- Nova sends **messages, session settings, uploads and voice audio**; the server
  holds the providers, the API keys, the tools, the MCP servers and the quota.
- Streaming goes over a single SSE endpoint (`GET /sessions/:id/stream`).
- Every account is a `(base URL, API key)` pair, so one app can front several
  servers at once.
- Implementation details for every subsystem are documented in
  [AGENTS.md](AGENTS.md).

## Quick Start

### Requirements

| Component | Requirement |
| --------- | ----------- |
| Server | [chat.nvim](https://github.com/wsdjeg/chat.nvim) with the HTTP Server enabled |
| Device | Android 7.0 (API 24) or newer, reachable from the server's network |
| Desktop | Windows / macOS / Linux, no JDK needed - the release asset carries its own runtime - see [Desktop client](#desktop-client) |
| API key | Required - the HTTP Server refuses to start without `http.api_key` |

### Configure the chat.nvim HTTP Server

```lua
require('chat').setup({
  http = {
    host = '127.0.0.1',
    port = 7777,
    api_key = 'your-secret-key',  -- required to start the HTTP Server
  },
})
```

### Install Nova

Download the APK from the
[PreRelease](https://github.com/wsdjeg/Nova/releases/tag/prerelease) page and
install it on your Android device (Android 7.0+).

### Connect to chat.nvim

1. Open Nova -> menu -> **Account management**.
2. Tap the FAB and fill in your server address (e.g. `http://192.168.1.100:7777`)
   and the API key.
3. Tap **Test connection** to verify, then save. The session list loads
   automatically.

## Usage

### Accounts

| Action | How |
| ------ | --- |
| Add account | Account management -> FAB button -> fill in URL, API key, color -> Test -> Save |
| Set default | Tap the row, or tap the star button on the right of the row |
| Edit | Tap the pencil button, or long-press a row |
| Enable / disable | Toggle the switch on line 1 of the row (a disabled account is excluded from the session list and from auto refresh; its local sessions are kept) |
| Delete | Tap the trash button on the right of the row -> confirm (the account's local sessions are deleted too, so the dialog names the account) |
| WeChat login | Open the account (pencil) -> **WeChat login** |
| Lark login | Open the account (pencil) -> **Lark login** |
| Import | Account management -> menu -> **Import** (select a JSON file) |
| Export | Account management -> menu -> **Export** (saves a JSON file) |

Every row uses one uniform three-line layout - the current account only gets a
badge, it is never laid out differently:

| Part | Content |
| ---- | ------- |
| Left edge | 4dp color bar with the account's tag color (account color > global setting) |
| Line 1 | Account name + badge group (**current account**, **connection status**, `已禁用`) + **enable switch** |
| Line 2 | Server URL |
| Line 3 | Last-used time (relative under 24h, `MM-dd` afterwards) |
| Right side | Star (set as current; solid and disabled on the current account), pencil, trash |

### Sessions

| Action | How |
| ------ | --- |
| View sessions | Open the app - sorted by last message time, pinned first |
| Search | Tap the search icon in the session list toolbar |
| Create session | FAB button in the session list |
| Session settings | Chat -> menu -> **Settings** (title / provider / model / cwd / bridge / upload directory / reasoning effort / ASR engine) |
| Pin / Unpin | Swipe right to pin, swipe left to unpin (or use session settings) |
| Delete session | Chat -> menu -> **Delete session** (or long-press in the list) |
| Clear session | Chat -> menu -> **Clear session** |
| Token usage | Shown in the session list, the chat toolbar's detail block and session settings |
| Usage stats | Session list -> menu -> **Usage stats** |
| Server logs | Session list -> menu -> **Server logs** (choose the account in the toolbar spinner) |

Selecting a provider in session settings resets the model list to that provider's
models. If the provider's model list has not finished loading on the server yet,
the model field shows a loading placeholder - saving is still allowed, and the
server picks the provider's first available model for you. The resolved model is
read back afterwards, so the session info always shows the model actually in use.

### Reasoning effort

The Reasoning Effort spinner offers three portable levels plus a fallback, and
maps one-to-one onto `PUT /session/:id/reasoning`:

| Spinner entry | Sent value | Effect |
| ------------- | ---------- | ------ |
| Default | JSON `null` | Clear the stored value so the request uses the provider's own default depth |
| Low | `"low"` | Ask the model to think briefly |
| Medium | `"medium"` | Balanced |
| High | `"high"` | Ask the model to think the longest |

The server stores the string verbatim and lets each provider map it to its own
`reasoning_effort`; levels a provider does not understand are silently ignored
instead of failing the request. The value is persisted locally per session and
read back from the session detail and the SSE snapshot, so the spinner always
shows what the server is actually using. A change is refused while the session
is generating - stop generation first.

### ASR engine

The Speech Recognition Engine spinner is a **per-session** property stored on the
server. It only decides which engine `POST /asr` asks for when Nova uploads
audio - it does not change whether Nova records at all (that is the client-side
**Voice input mode** in app settings).

| Spinner entry | Sent value | Effect |
| ------------- | ---------- | ------ |
| Follow server default | JSON `null` | Clear the value; the request carries no `?engine=` and the server's `asr.engine` decides |
| `<engine display name>` | `"name"` | The uploaded request carries `?engine=name` |

- The whole section is visible only when `GET /asr` reports
  `engine_override: true`. An older server (`404`) or one that ignores `?engine=`
  keeps the section hidden - a selector that would do nothing is not shown.
- If the server reports an `asr_engine` that is no longer installed, it is kept
  and appended to the spinner instead of being silently reset to default, so
  saving without touching it does not overwrite the stored value.
- Unlike reasoning effort, the ASR engine can be edited while the session is
  generating; the choice takes effect on the next voice upload.

### Quota & Balance

Session settings shows a **Quota & Balance** card. It is a completely separate
data source from Nova's token usage numbers: the provider itself reports its
account state and Nova renders each meter as one row.

| Meter | Shape | Row |
| ----- | ----- | --- |
| Subscription windows | `meters: [{ label, percent }]` | one row per window the provider declares: window icon (clock for hour windows like `5h`, calendar for day / week / month windows like `7d` / `1m`), window label, horizontal meter, percentage |
| Account balance | `balance: { available, currency, total, granted?, topped_up? }` | wallet icon, `Account Balance`, right-aligned monospace amount (`¥110.00`), optional `Granted ¥100.00 · Topped up ¥10.00` detail line |

- Fetched for the session's current provider once when the page opens and again -
  forced - whenever the provider changes.
- The refresh button re-fetches with `refresh=true`, bypassing the server's 60s
  TTL, and shows how old the snapshot is. A failed fetch keeps the last known
  values next to a stale-data hint instead of wiping them.
- A provider that reports no meter (`supported: false`) or a server without the
  endpoint hides the whole card - that is a normal configuration, not an error.
- Balance amounts are rendered exactly as the endpoint wrote them (`110.00`), so
  trailing zeros survive and the monospace column stays put. Unknown currencies
  fall back to the bare ISO code (`HKD 110.00`).
- `available: false` (calls refused, e.g. 402) is forwarded rather than derived
  from the amount: the amount stays visible, turns the `error` color, and the
  detail line becomes a refusal hint.

### Session trash

Deleting a session moves it to the server-side recycle bin, so an accidental
delete is recoverable.

| Action | How |
| ------ | --- |
| Browse trash | Session list -> menu -> **Trash** |
| Restore snapshot | Tap the restore button on a row (or open the row and choose **Restore**) |
| Delete permanently | Tap the delete button on a row -> confirm |
| Refresh | Trash -> menu -> **Refresh** |

Each server keeps its own `trash` directory and Nova aggregates every configured
account into one list (each row carries the account tag of the server it belongs
to). Restoring a snapshot writes the session back into the server-side cache and
loads it into memory, so it reappears in the session list right away - the
server deliberately does not open an editor window, because the request usually
comes from a remote client. Use `/restore <id>` inside Neovim to jump into it
locally.

The same session can be deleted more than once, which leaves several snapshots
behind (`<id>.json`, `<id>~1.json`, ...). They share one session id, so Nova
addresses each entry by its **file name** instead: the `~1` marker is shown next
to the title and the full file name is listed in the entry dialog.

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

### Chat toolbar session info

The toolbar has one always-visible row that carries **only the session title**.
Everything else lives in a detail block behind a tap:

| Row | Content | Default |
| --- | ------- | ------- |
| Summary row | Session title | visible |
| Detail row 2 | provider · model | hidden |
| Detail row 3 | cwd path | hidden |
| Detail row 4 | token usage + ⚡ cache-hit ratio | hidden (and hidden anyway while total tokens = 0) |

- Tap the title row -> the detail block expands and the title switches from the
  theme's toolbar title appearance to 16sp bold.
- Tap anywhere outside the title row (message list, input box, send button) ->
  the detail block collapses. Collapsing happens on `ACTION_DOWN` without
  consuming the event, so tapping the input box collapses the block and focuses
  the input in one gesture.
- There is no chevron / toggle glyph; the only feedback is the detail block and
  the title size. Expand state is per screen (not persisted) and never triggers
  a refetch - values are kept up to date regardless of visibility.

### Message actions & skills popup

The toolbar search box searches messages within the current session
(`GET /session/:id/search?q=`) and offers prev/next buttons to jump between
matches; the navigation icon turns into a cancel (X) button while searching.

The skills popup appears when the input starts with `/` and contains no space.
Full-width slash variants (`／`, `⁄`, `∕`) are normalized automatically, so
Chinese IME input works with slash commands and skill names too. The skill list
is fetched from the server (5-minute cache) and shows loading / error / empty
states inline.

Input starting with `/` is sent as a skill command and **never appended to the
message list**:

- No optimistic (pending) bubble is inserted, because the server stores no user
  message with that text - a pending bubble could never be replaced and would
  stay on screen forever.
- The send button does not switch to the stop state: a skill runs on the server
  queue without an LLM request, so there is nothing to cancel.
- Content-type skills (`/help`, unknown-command hints) still show up as a
  server-appended assistant message, picked up by the auto refresh.
- State-type skills (`/title`, `/model`, `/provider`, `/cwd`, `/pin`, `/retry`)
  stay silent - their state change is reflected in the toolbar by the same auto
  refresh.

Each assistant reply carries a compact token badge showing that request's
consumption (`↑prompt ↓completion`, plus `⚡cache%` when the provider served part
of the prompt from its prefix cache). For rounds that used tool calls, the badge
is rendered after the tool-call list so every LLM request in the round is
accounted for.

### Thinking process

Reasoning models (DeepSeek-style `thinking`) return the model's internal
reasoning in a separate `reasoning_content` field instead of mixing it into
`content`. Nova keeps the two apart and renders the reasoning as its own card
placed above the answer:

- **Title tells the state.** While only reasoning has arrived and the answer is
  still empty, the title reads `🧠 Thinking…`. As soon as answer text starts
  streaming - or once the message is persisted - it falls back to
  `🧠 Thinking`.
- **Collapsed by default.** The card shows 2 visual lines; the expand hint
  (bottom-right) only appears when the content actually overflows, so short
  thoughts never carry a dead control. The whole header row toggles too.
- **Same Markdown styling as answers.** Reasoning is rendered with the AI
  message's renderer, so code blocks, lists, headings and quotes look exactly
  like the answer body.
- **Expand state survives refresh.** The fold state is stored per message under
  a stable key, so SSE updates and the periodic auto refresh never reset what
  you opened.
- **No empty bubble.** A message with reasoning but no answer text yet shows the
  reasoning card alone; the card shares the parent message's timestamp, so it
  adds no extra date separator.
- **Copy works.** Long-pressing the card offers **Copy**, which copies the raw
  reasoning text (not the rendered Markdown).

### Streaming replies

In-progress replies are streamed from `GET /sessions/:id/stream`. The stream
carries text, reasoning, tool calls and the per-request usage; a `snapshot` frame
on (re)connect seeds the buffer authoritatively, `delta` frames append, and
`done` finalizes.

When `done` reports `complete: true`, the reply is persisted on the server, but
Nova still needs one round trip to pull the official message into the list.
Dropping the streaming tail at that moment makes the reply blink away and come
back, so the tail is **frozen** instead: it keeps the same stable key, its text
is replaced by the `done` payload, it stops publishing updates, and it is
released only when the history message arrives. A `done` with `complete: false`
(aborted) is discarded immediately, since that partial text never enters
history.

### Usage stats

Session list -> menu -> **Usage stats** opens a server-side usage dashboard
(`GET /usage-stats`). The server keeps three aggregation layers (total / hourly /
daily) and the viewer picks the right one for the selected time window.

| Control | Effect |
| ------- | ------ |
| Window chips | All / last 24 hours / last 7 days / last 30 days |
| Provider spinner | Restrict to one provider, or keep **All** |
| Model spinner | Restrict to one model; options follow the selected provider |
| Refresh | Re-fetch the current window from the server |
| Clear | `DELETE /usage-stats` - wipes every layer after a confirmation dialog |

Each row shows the request count, total / prompt / completion tokens, and the
cache-hit ratio (`cached_tokens / prompt_tokens`). The summary line aggregates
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
references. The upload path can be configured per session.

How a picture travels:

1. Pick one or more images; each is uploaded and reports a relative `path`
   (e.g. `images/a.png`) plus the original local Uri.
2. The paths accumulate as chips in a row **above** the input row (hidden when
   empty, so the input keeps its height). The send button refuses to send while
   an upload is still running.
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
| Auto (default) | Try the server first (`POST /asr`). If the server has no such endpoint (`404`), silently fall back to local recognition and remember that server, so later attempts go straight to local |
| Server only | Only the server. The remembered `404` is ignored (one attempt is made), a `404` shows "this server has no speech recognition" instead of downgrading, and a missing configured server address shows an error |
| Local only | Only on-device recognition (Vosk offline model, else the system `RecognizerIntent`). No audio leaves the phone |

The mode is read fresh on every voice tap, so changing it in app settings takes
effect immediately - no need to rebuild the chat page.

#### Server-side recognition (Auto / Server only)

- Nova records with its own `AudioRecord` (16 kHz / mono / 16-bit PCM) and wraps
  the samples into a WAV file; an empty capture is never uploaded and shows
  "No speech recognized".
- The recording stops automatically after 60 seconds and is uploaded right away.
- `POST /asr` returns `{ text, language, duration_ms, engine }`. The recognized
  text is normalized (CJK spacing, sentence punctuation) and appended to the
  existing draft, so continued dictation works the same as with Vosk.
- Response codes are surfaced as-is: `404` means "this server predates `/asr`"
  (handled by the mode rules above), `503` means no engine / model is available
  and the server's error text is shown verbatim, `400` unknown engine and other
  errors are reported as failures.
- If the session's `asrEngine` is no longer installed (server answers
  `400 unknown engine`), Nova retries **once** with the same WAV and no
  `?engine=` (the server default) after showing a notice, instead of failing.
- Leaving the page cancels listening and invalidates in-flight requests, so a
  late reply never rewrites the input box.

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
happens on the Feishu site, so the server hands back an `authorize_url` instead
of a QR code and the authorization code travels back in a second request.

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
`redirect_uri` is not registered under *Security Settings -> Redirect URLs* in
the Feishu admin console (default `https://localhost/callback`, overridable with
`integrations.lark.user.redirect_uri`).

### App settings

No configuration file is needed - everything is set up inside the app.

| Setting | Options |
| ------- | ------- |
| Theme | System / Light / Dark |
| Language | System / English / Chinese |
| Default provider | Fetched from the server |
| Default model | Depends on the selected provider; leave it empty (or keep the loading placeholder) to let the server auto-select the first available model |
| Account tag color | Auto (by account ID) or a fixed color from the unified five-color palette |
| Voice input mode | Auto (server first) / Server only (chat.nvim `/asr`) / Local only (Vosk / system) |

## Desktop client

The same Nova is also a **JavaFX desktop app** (`:desktop` module, JDK 17+). It
reuses the whole `:core` layer - `AccountStore`, `SessionStore`, `SettingsStore`,
`ApiClient`, `ChatStreamHelper`, `ImageCacheStore`, `WavEncoder` - so both ends
talk to chat.nvim the same way, and only the UI differs.

| Area | What the desktop client does |
| ---- | ---------------------------- |
| Session list | Search box (title match), pin-first sorting, local cache shown instantly and refreshed from the server, 10 s auto refresh |
| Chat | SSE streaming with the frozen-tail hand-over, reasoning / tool cards (collapsible), per-round token badge, time separators, collapsible session info (title → provider·model → cwd → token usage) |
| Messages | Copy / delete (server index) with a right-click menu, per-session retry / clear / HTML preview |
| Images | Pick → `POST /session/:id/upload` → attachments collect as chips → send as `images: [{path}]`; bubbles load thumbnails from `GET /session/:id/file` through the shared `ImageCacheStore` |
| Voice | `POST /asr` with a 16 kHz mono WAV captured via Java Sound (`TargetDataLine`); the same Auto / Server-only / Local-only preference |
| Slash commands | Typing `/` opens the skill list from `GET /skills` (5 min cache) and inserts `/name ` |
| Session settings | Title, cwd, upload dir, provider, model, reasoning effort, per-session ASR engine, account meters with manual refresh, bridge, token usage |
| Accounts | Color bar, connection probe, last-used time, enable toggle, row actions (delete asks for confirmation), JSON import / export, per-account **WeChat** QR login and **Lark** user authorization |
| Other windows | Session trash (cross-account, restore / purge), usage stats, server runtime logs (`/logs` cursor polling), app settings, about with update check |

### Run it

Every release carries one zip per platform. Grab the asset that matches your
machine from the [releases page](https://github.com/wsdjeg/Nova/releases),
unzip it and start the app - each package carries its own Java runtime
(jpackage `--type app-image`), so **no JDK is needed**:

| Platform | Asset | After unzipping |
| -------- | ----- | --------------- |
| Linux x64 | `Nova-v{version}-desktop-linux-x64.zip` | run `Nova/bin/Nova` |
| Windows x64 | `Nova-v{version}-desktop-win-x64.zip` | run `Nova\Nova.exe` |
| macOS (Intel x64) | `Nova-v{version}-desktop-mac-x64.zip` | open `Nova.app` |

> Apple Silicon Macs run the Intel bundle through Rosetta: no separate arm64
> build is published, because the `macos-15` CI runner kept stalling in the queue.

> The macOS bundles are ad-hoc signed (no Apple Developer ID), so the first
> launch needs **right-click → Open** to get past Gatekeeper. If macOS refuses
> with "damaged", clear the download flag:
> `xattr -dr com.apple.quarantine Nova.app`.

Or build it yourself (needs a JDK 17+ on the build machine, because jpackage
packs the runtime of the JDK that runs the build):

```bash
# run straight from Gradle while developing
./gradlew :desktop:run

# self-contained app image: Nova/bin/Nova + its own runtime/
./gradlew :desktop:desktopAppImage

# zip it: desktop/build/distributions/Nova-desktop-<platform>.zip
./gradlew :desktop:desktopAppImageZip
```

Data lives in the per-platform application directory -
`~/.local/share/Nova` (Linux), `~/Library/Application Support/Nova` (macOS),
`%APPDATA%\Nova` (Windows) - using the same JSON structures as the Android
stores, plus a `cache/img_cache` directory for bubble thumbnails.

> jpackage cannot cross-build, so CI runs the desktop job on three runners
> (ubuntu / windows / macOS x64) and uploads one zip per platform. Building
> locally always produces the package for **your** machine: the JavaFX natives
> and the jlink runtime inside the image come from the JDK that ran the build.

## Build from source

```bash
git clone https://github.com/wsdjeg/Nova.git
cd Nova
```

Open the project in Android Studio, let Gradle sync, then press **Run**
(Shift + F10). A JDK 11+ toolchain is required.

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
| Desktop (`:desktop`) | JavaFX 22 (base / graphics / controls), JDK 17+, Java Sound capture, ZXing Core 3.5.3 |

## Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit with conventional commits (`feat:`, `fix:`, `refactor:`, `docs:`, `chore:`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

See [AGENTS.md](AGENTS.md) for the conventions and the detailed subsystem
documentation.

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

