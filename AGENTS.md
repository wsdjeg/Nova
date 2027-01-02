# Nova Android Chat App - Project Guide

## Tech Stack

| Item | Detail |
|------|--------|
| Language | Java |
| Min SDK | 24 (Android 7.0) |
| Target SDK | 34 (Android 14) |
| Build Tool | Gradle 8.0 |
| Network Library | OkHttp 4.12.0 |
| QR Code | ZXing Core 3.5.3 |
| Package Name | net.wsdjeg.nova |

## Core Modules

```
app/src/main/java/net/wsdjeg/nova/
├── SessionListActivity.java          # Session list (launcher, search, swipe actions)
├── ChatActivity.java                 # Chat screen (in-session search, skills popup, token usage)
├── ChatUploadHelper.java             # Image upload helper (batch, progress)
├── SessionImageLoader.java           # Bubble image loader (local Uri / file endpoint + caches)
├── ChatVoiceHelper.java              # Voice input helper (server ASR -> local Vosk / system fallback)
├── ChatVoiceRecorder.java            # Microphone capture -> WAV (POST /asr audio source)
├── ChatStreamHelper.java             # SSE buffer for the in-progress reply (content + reasoning + tool calls)
├── SessionSettingsActivity.java      # Session settings (title / provider / model / cwd / bridge / reasoning effort / quota)
├── SettingsActivity.java             # App settings (theme / language / session defaults) - no WeChat entry
├── AccountManagerActivity.java       # Account list (connection probing, default / edit / delete)
├── AccountEditActivity.java          # Account editor (+ per-account WeChat / Lark login entries)
├── AboutActivity.java                # About + update checker
├── LogViewerActivity.java            # In-app log viewer
├── ServerLogActivity.java            # Server runtime log viewer (/logs API)
├── UsageStatsActivity.java           # Usage stats viewer (window / provider / model filters)
├── TrashActivity.java                # Session trash (cross-account list, restore / purge)
├── ShareActivity.java                # Share target (image / text)
├── WeChatLoginActivity.java          # WeChat QR code login (per account, EXTRA_ACCOUNT_ID)
├── LarkLoginActivity.java            # Lark user authorization (per account, authorize_url + code)
├── api/                              # HTTP API modules (split from ApiClient, each under 500 lines)
│   ├── ApiConfig.java                # Per-account base URL / API key holder
│   ├── AsrApi.java                   # Server speech recognition (POST /asr + GET /asr engines)
│   ├── BridgeApi.java                # Bridge / integration endpoints
│   ├── ChatApi.java                  # Send message (POST /)
│   ├── FileApi.java                  # Session file read (GET /session/:id/file, blocking)
│   ├── LarkApi.java                  # Lark user authorization (status / code / credentials)
│   ├── MessageApi.java               # Message fetch / pagination / delete / search
│   ├── ProviderApi.java              # Provider / skill list endpoints
│   ├── QuotaApi.java                 # Account meters snapshot (GET /quota: meters + balance)
│   ├── ServerApi.java                # Server logs / connection test / HTML preview
│   ├── SessionActionApi.java         # Stop / clear / retry session actions
│   ├── SessionApi.java               # Session list / create / delete / detail
│   ├── SessionSettingsApi.java       # Title / provider / model / cwd / pin / reasoning / asr updates
│   ├── StreamSubscription.java       # SSE subscription (auto-reconnect)
│   ├── TrashApi.java                 # Session trash (list / restore / purge)
│   ├── UploadApi.java                # Image upload + upload directory
│   ├── UsageStatsApi.java            # Usage stats query / clear
│   └── WeChatApi.java                # WeChat login status / credentials
├── ApiClient.java                    # HTTP API facade (delegates to api/ modules)
├── AsrResult.java                    # POST /asr result (text / language / durationMs / engine)
├── AsrEngine.java                    # One ASR engine entry (name / displayName / available / reason / isDefault)
├── AsrCapabilities.java              # GET /asr capability snapshot (engines + default + engine_override)
├── SettingsManager.java              # Settings management (+ per-account provider display-name cache)
├── SessionManager.java               # Session management (persists reasoning_effort + asr_engine)
├── AccountManager.java               # Account management
├── Session.java                      # Session model (incl. reasoningEffort / asrEngine)
├── Message.java                      # Message model (content / reasoning_content / tool calls / images)
├── ChatMessage.java                  # Chat message DTO
├── ImageRef.java                     # Image reference DTO (path / media_type; local paths only)
├── MessageUsage.java                 # Per-request token usage model
├── StreamEvent.java                  # SSE frame DTO (snapshot / delta / tool_call / partial / done)
├── StreamSnapshot.java               # SSE snapshot entry (in-progress state, incl. reasoning / reasoning_effort)
├── ToolCall.java                     # Tool call DTO
├── ToolCallFunction.java             # Tool call function DTO
├── ToolCallState.java                # Tool call state DTO
├── Provider.java                     # Provider DTO (name / displayName / models)
├── ProviderQuota.java                # Account meters snapshot for one provider (meters + balance)
├── QuotaMeter.java                   # Single quota window ("5h 30%")
├── QuotaBalance.java                 # Account balance ("¥110.00", currency symbol / available flag)
├── Skill.java                        # Skill DTO
├── UsageStats.java                   # Usage stats aggregate model
├── UsageRecord.java                  # Single provider / model usage record
├── LogsPage.java                     # GET /logs answer (logs + total / next cursor + reset)
├── TrashEntry.java                   # Trash snapshot model (addressed by file name)
├── Account.java                      # Account model
├── WeChatLoginResult.java            # WeChat login result model
├── LarkLoginResult.java              # Lark user authorization result model
├── SessionAdapter.java               # Session list adapter (swipe, pin)
├── MessageAdapter.java               # Message adapter (DiffUtil, fingerprints, reasoning cards, usage badges)
├── AccountAdapter.java               # Account list adapter (color bar, badges, row actions)
├── SkillAdapter.java                 # Skills autocomplete popup adapter
├── LogAdapter.java                   # Log viewer list adapter
├── ServerLogAdapter.java             # Server runtime log adapter
├── TrashAdapter.java                 # Trash list adapter
├── ProviderLabelAdapter.java         # Provider spinner adapter (renders display_name, keeps module name)
├── QRCodeUtils.java                  # QR code generation (ZXing)
├── VoskSpeechRecognizer.java         # Offline speech recognition (model loaded from VoskModelStore)
├── VoskModelStore.java               # Offline model dir state / validation / disk usage / delete
├── VoskModelDownloader.java          # Offline model on-demand download (resume + sha256 + safe unzip)
├── MarkdownUtils.java                # Markdown preprocessing
├── InlineCodeSpan.java               # Inline code styling
├── NovaSyntaxHighlight.java          # Code block syntax highlighting (Markwon SyntaxHighlight impl)
├── SyntaxLanguages.java              # Per-language lexical rules for code blocks
├── TablePremeasurePlugin.java        # Table pre-measure (no table flicker while streaming)
├── NovaTableTheme.java               # Table theme (zebra striping off so inline code stays visible)
├── TagColorPicker.java               # Account tag color picker (shared palette)
├── PopupHelper.java                  # Popup menu helper
├── ToolContentScrollView.java        # Scrollable tool-call content
├── TimeUtils.java                    # Time formatting
├── NovaLog.java                      # In-app logging system
└── NovaApplication.java              # Application entry
```

### Message List Item Types (`MessageAdapter`)

`visibleItems` is a heterogeneous list; each item maps to its own view type:

| Item | View type | Notes |
|------|-----------|-------|
| `Message` | user / assistant / error / notice | Body bubbles |
| `ReasoningItem` | `TYPE_REASONING` | Thinking card (`reasoning_content`), one per assistant message |
| `ToolCallItem` | tool call card | One per entry in `tool_calls` |
| `RoundUsageItem` | usage badge | Per-request token badge, rendered after tool calls |
| `TimeSeparatorItem` | date divider | Inserted when a gap crosses a threshold |

A stub `Message` with empty content but non-empty reasoning is **never** drawn as
an empty bubble: the reasoning card is emitted instead. Fold state for reasoning
and tool cards is kept in adapter-level sets keyed by stable key, so
`notifyDataSetChangedWithUpdate` and SSE refreshes never lose expansion.

### Message Card Shadow & Radius (unified)

The **four** chat message cards share **one** corner radius (16dp), **one** padding
(12dp), **no border** and **one** shadow spec, so they read as one family. The
values live in `res/values/dimens.xml` as tokens - never write the literals again:

| Token | Value | Meaning |
|-------|-------|---------|
| `message_card_radius` | 16dp | every chat card's corner radius |
| `message_card_padding` | 12dp | every chat card's inner padding |
| `message_card_elevation` | 3dp | every chat card's shadow height (cap, see "Adaptive Shadow Height") |
| `message_card_elevation_ref_height` | 600dp | height above which the shadow shrinks |
| `tool_content_radius` | 4dp | `message_card_radius - message_card_padding` (tool inner block) |

| Card | Android host | Shadow |
|------|--------------|--------|
| User bubble | `item_message_user.xml` -> `messageText` (`user_message_bg`) | `android:elevation="@dimen/message_card_elevation"` + `outlineAmbient/SpotShadowColor=@color/message_shadow_color` |
| Reasoning | `item_reasoning.xml` -> card `LinearLayout` (`reasoning_bg`) | same |
| Content (assistant) | `item_message_bot.xml` -> `CardView` | `app:cardElevation="@dimen/message_card_elevation"` + same outline colors |
| Tool call / result | `item_tool_call.xml` / `item_tool_result.xml` -> card `LinearLayout` (`tool_call_bg` / `tool_result_bg`) | same |

Desktop (`ChatPane`) mirrors those tokens as Java constants (`CARD_RADIUS = 16`,
`CARD_PADDING = 12`, `TOOL_CONTENT_RADIUS = CARD_RADIUS - CARD_PADDING`,
`BUBBLE_PADDING = CARD_PADDING`) and applies them through two helpers:
`cardSurfaceStyle()` (radius + padding, used by the bubble, the reasoning card and
the tool cards) and `createCardShadow()` (`CARD_SHADOW_COLOR`
`rgba(30, 60, 100, 0.10)`, radius 6, offsetY 2, spread 0), applied to the same
three places plus the tool cards. Keep both ends in sync by name.

Rules to keep when touching this code path:

- `message_shadow_color` is its own color (`values/colors.xml` `#991E3C64`,
  alpha ≈ 60%; `values-night/colors.xml` `#B3000000`, alpha ≈ 70%). Do **not**
  reuse `card_shadow_color` - that one belongs to the big settings / about cards
  and is deliberately stronger. Chat bubbles must stay light.
- **The color alpha is a weight, not the final opacity.** hwui's `drawShadow`
  multiplies it by the theme's `ambientShadowAlpha` / `spotShadowAlpha`, which
  Material / AppCompat on API 28+ lowered to **0.039 / 0.19** (it was 0.15 / 0.30
  before P):

  ```
  final ambient = colorAlpha × 0.039   ->  the ring on all four sides
  final spot    = colorAlpha × 0.19    ->  the offset blob on one side
  ```

  So the old `0x22` (13%) really drew 0.5% / 2.5%: the surrounding ring did not
  exist, and bumping `0x22` to `0x40` only moved it to 0.5% -> 1.5% (still
  invisible). That is why the shadow looked absent no matter how the color was
  tuned. The 60% / 70% values are the *weight* that lands ambient ≈ 2.3% and
  spot ≈ 11–13% - still below the platform default (all-black at 3.9% / 19%),
  which is what keeps a bubble from looking like it floats. Do not drop back
  under `0x80`: that is the invisible range again.
- **Ambient ignores the RGB.** `SkShadowUtils` forces the ambient color to
  `SkColorSetARGB(alpha, 0, 0, 0)`, so the blue-grey `1E3C64` only tints the spot
  blob. Making the ring stronger is alpha-only.
- **Do not raise `ambientShadowAlpha` / `spotShadowAlpha` to fix this.** Both are
  read once per *window* (`HardwareRenderer#setLightSourceAlpha` from
  `obtainStyledAttributes(null, R.styleable.Lighting)`), not per view, so a
  `android:theme` overlay on a bubble does nothing - and putting them on the
  activity theme (or `Base.Theme.MyAndroidApp`) drags the Toolbar, the FAB and
  the skills popup along with it.
- Elevation stays 3dp. Raising it (or reusing the 4dp of `Widget.Nova.Card`) makes
  a message bubble look like it is floating above the page; dropping it back to
  2dp makes the shadow invisible on the `#FFFFFF` chat page.
- Elevation (spread) and the color alpha (density) are tuned **together**:
  ambient blur radius is ≈ `elevation / 2` (3dp -> 1.5dp) while the alpha decides
  the density. The 10% + 2dp pair was invisible, 13% + 3dp was still invisible
  (see the multiplier above); the current spec is 60% + 3dp.
- API 24-27 ignore `outlineAmbient/SpotShadowColor` and always use the platform
  default (all-black at the light-source alpha), i.e. those versions were already
  drawing 3.9% / 19%; raising the weight brings 28+ up to the same visible range
  instead of making the two disagree.
- The shadow follows the **background outline**, so the elevation goes on the view
  that owns the rounded background: `messageText` for the user bubble, the card
  `LinearLayout` for reasoning, the `CardView` for the assistant bubble. Never
  move the assistant elevation onto `messageText`: `CardView` calls
  `setClipToOutline(true)` and clips a child's shadow away.
- The containers in between set `clipChildren="false"` / `clipToPadding="false"`,
  otherwise the shadow is cut at the item edge. The 6dp item padding is what
  leaves room for it - do not shrink it.
- `reasoning_bg.xml` radius is `@dimen/message_card_radius` (16dp), the same as
  `ai_message_bg.xml`: the reasoning card is a content card, and a 12dp radius
  next to a 16dp one reads as a different component. Desktop's
  `buildReasoningCard` keeps `-fx-background-radius: 16` (via `CARD_RADIUS`) for
  the same reason.
- **No border on the reasoning card.** `reasoning_bg.xml` has no `<stroke>`, and
  `buildReasoningCard` sets no `-fx-border-color`. The thinking card shares the
  bubble's fill + radius + shadow only; a 1dp `#BDBDBD` outline next to the
  borderless assistant bubble reads as a second component family (and is the
  first thing users notice as "思考卡片还是有边框"). Do not re-add a stroke
  there - if a card needs to be told apart from a bubble, use the text color /
  title, not an outline.
- **Tool call / result cards are part of this set.** They used to be the odd one
  out: same fill and same 16dp radius as the content card but no shadow and a
  10dp padding, so they read as "the content card with the shadow switched off" -
  a flat block next to a lifted bubble. They now carry
  `android:elevation="@dimen/message_card_elevation"` + `message_shadow_color`
  and `padding="@dimen/message_card_padding"` like the other three. Do not strip
  them again: if a tool card needs to be told apart, the monospace content block
  (`tool_content_bg`) is what does it.
- Error / notice bubbles are **not** part of this set: they keep their own 12dp
  radius, their 1dp border and no shadow (they are system text, not a card).
- **A sibling under an elevated card must be lifted above it via `translationZ`.**
  `item_message_bot.xml` puts `usageText` (the token badge) right under the
  `CardView`, in the same `LinearLayout`. `ViewGroup#dispatchDraw` sorts children
  by Z (`buildOrderedChildList`) as soon as any child has elevation, so the
  `CardView` (3dp) is drawn **after** `usageText` (0) and its shadow paints over
  the digits — the badge looks "3/4 covered" and only on the last content card
  (the spot displacement grows with the distance from the window's light centre,
  so the lowest / tallest card shows it most). `usageText` therefore carries
  `android:translationZ="1dp"` (draw order only — no background, hence no
  outline, hence no shadow of its own) plus `layout_marginTop="6dp"` to leave the
  shadow room (previous item's 6dp padding + 2dp margin = the 8dp
  `RoundUsageItem` effectively gets). Do not take `translationZ` off
  `usageText`, and do not shrink that margin back to 2dp: the shadow is drawn
  regardless of Z order, only the *text on top* is what the Z fixes.
  `item_round_usage.xml` needs nothing — it is its own item, so no elevated
  sibling shares its parent.
- **Never write these literals again.** Radius / padding / elevation come from
  `dimens.xml` on Android (`@dimen/message_card_*`) and from `CARD_RADIUS` /
  `CARD_PADDING` on desktop (`cardSurfaceStyle()`); a literal `16` / `10` / `12`
  in a new card is exactly how the four cards drifted apart in the first place.

### Adaptive Shadow Height (tall cards must not grow a grey band)

A content card taller than the screen shows a visibly thick grey band under its
bottom edge, while a short bubble looks fine with the same 3dp elevation.

The platform spot shadow is **not** a fixed offset: Skia derives it from the
outline scaled about the view's local origin and pushed away from the window
light (`src/core/SkDrawShadowInfo.h`, `GetSpotParams` / `GetSpotShadowTransform`):

```
zRatio = clamp(elevation / (lightZ - elevation), 0, 0.95)
scale  = clamp(lightZ / (lightZ - elevation), 1, 1.95)      // multiplies absolute px
offset = zRatio * (cardCenter - light)                      // light sits at window top
blur   = lightRadius * zRatio
```

The framework light comes from `core/res/res/values/dimens.xml`
(`light_z = 600dp`, `light_radius = 800dp`, `light_y = 0dp` - i.e. the top edge
of the window). So everything scales with `elevation × distance from the light`:

| Card height | bottom-edge drift (`(scale-1) × height` for 3dp) |
|---|---|
| 100dp bubble | ≈ 0.5dp - invisible |
| 600dp | ≈ 3dp |
| 3000dp (two screens) | ≈ 15dp, plus offset + blur -> 20-25dp band |

`MessageAdapter#installAdaptiveShadow(View card)` (called from
`onCreateViewHolder` for all four cards, on the view that owns the outline:
`cardContent` / `reasoningCard` / `toolCallCard` / `toolResultCard` / user
`messageText`) therefore shrinks the elevation as the card grows:

```
height <= @dimen/message_card_elevation_ref_height (600dp) -> 3dp   (unchanged)
height >  600dp -> 3dp * 600dp / height                              (a few tenths)
```

Rules to keep when touching this code path:

- **Do not "fix" it by lowering `message_card_elevation` globally.** The band is
  proportional to `elevation × height`, so a smaller constant only hides the
  small-card shadow we deliberately keep (see "the current spec is 60% + 3dp").
  The shrink has to be conditional on height, which is why it lives in code.
- **Do not switch the shadow off (elevation 0) above some threshold.** A tall
  reply is still a card; a hard cut would make long answers visibly change
  surface family at an arbitrary length.
- It is driven by `OnLayoutChangeListener`, not by `onBindViewHolder`: the height
  only exists after layout, and streaming re-renders the card every 80 ms. The
  listener is installed once per ViewHolder (so once per recycled view) - do not
  move it into `onBind` where it would stack listeners.
- The early-return compares the target with `getElevation()` and `setElevation`
  never triggers a layout pass, so there is no layout loop.
- `CardView` must be updated through `setCardElevation(...)` (its `CardViewImpl`
  owns the shadow), the other three through `View#setElevation`. The helper
  branches on `instanceof CardView` - keep that check if a fifth card is added.
- Desktop needs nothing: JavaFX `DropShadow` (see `ChatPane#createCardShadow`)
  has a constant radius/offset and does not scale with the node's size.
- The token `message_card_elevation_ref_height` is the only new knob; it is
  `600dp` ≈ one screen, i.e. "past this the card stops looking like a floating
  bubble". Tuning it moves the whole curve, so change it in `dimens.xml` only.

### Tool Card Inner Content Radius (concentric)

The tool call / result card (`item_tool_call.xml` / `item_tool_result.xml`) is a
16dp rounded card with 12dp padding (`@dimen/message_card_radius` /
`@dimen/message_card_padding`). Its content block used to be filled with a
**square** `@color/code_block_bg` rectangle, so the inner corners cut straight
across the outer 16dp arc — the bottom-left / bottom-right corner of the card is
where it reads as "round outside, square inside".

```
inner radius = card radius - card padding = 16dp - 12dp = 4dp
               (@dimen/tool_content_radius)
```

| Part | Where |
|------|-------|
| Card | `LinearLayout` with `@drawable/tool_call_bg` / `tool_result_bg` (`@dimen/message_card_radius`) + `padding="@dimen/message_card_padding"` |
| Content block | **`ToolContentScrollView`** (`contentScrollV`) — `@drawable/tool_content_bg` (`@dimen/tool_content_radius`) + `clipToOutline="true"` |
| Text | `argsText` / `contentText` — no background any more |

Rules to keep when touching this code path:

- The background belongs on the **clipping viewport** (`ToolContentScrollView`),
  never on the `TextView`. `applyFoldState` collapses that view to 1 line
  (`setScrollViewHeight`), which clips the TextView — a radius drawn on the
  TextView bottom is cut away and the corner is square again.
- `tool_content_bg.xml` uses `@dimen/tool_content_radius`; do not reuse
  `@color/code_block_bg` directly (that is the square fill) and do not put a
  radius on the TextViews. The token is computed from the two card tokens, so
  changing the card padding means changing `tool_content_radius` too
  (16 - 12 = 4).
- The card and its wrapper keep `clipChildren="false"` / `clipToPadding="false"`;
  turning clipping on there would cut the card fill outside the content radius.
- `clipToOutline="true"` goes on `contentScrollV` so scrolled text stays inside
  the rounded outline (`GradientDrawable` supplies the outline).
- Desktop mirrors it: `ChatPane#toolTextNode` and the expanded `ScrollPane` both
  use `TOOL_CONTENT_RADIUS` (`CARD_RADIUS - CARD_PADDING`).
- The tool cards now share the message-card shadow + padding (see "Message Card
  Shadow & Radius"), so this section is only about the **inner** block radius -
  do not re-flatten the card itself.

### Table Pre-Measure (`TablePremeasurePlugin`) — no flicker while streaming

Markwon 4.6.2's `TableRowSpan` only learns its width inside `draw()`
(`SpanUtils.width(canvas, text)`), so **the first measure of a table is always
wrong**:

```
getSize()   layouts 为空 -> 不写 FontMetricsInt，直接 return width (= 0)
draw()      spanWidth = SpanUtils.width(canvas, text)
            if (recreateLayouts(spanWidth)) { width = spanWidth; makeNewLayouts(); }
            if (height != maxHeight) invalidator.invalidate()
                                    -> TableRowsScheduler -> view.setText(view.getText())
```

So every `setMarkdown` produces one collapsed frame (0-wide rows, single-line
height) before the invalidator's second `setText` fixes the height. Streaming
re-renders every `PUBLISH_THROTTLE_MS` (80 ms), which is why a table inside the
in-progress reply visibly collapses and pops back a dozen times per second.

`TablePremeasurePlugin` (registered on **both** Markwon instances in
`MessageAdapter`, and in `AboutActivity`) runs one throwaway `TableRowSpan#draw`
in `afterSetText`, so the layouts / width / height already exist when the real
measure happens.

Rules to keep when touching this code path:

- The plugin must be registered **before** `TablePlugin.create(...)`.
  `TablePlugin#afterSetText` is what installs the `TableRowSpan.Invalidator`
  (`TableRowsScheduler.schedule`); pre-measuring while it is still `null` is
  exactly what stops `draw()` from firing the extra `view.setText(view.getText())`
  full re-layout. Registering after `TablePlugin` reintroduces the second pass.
- The pre-measure width must use the same source as `SpanUtils#width`:
  `textView.getWidth() - paddingLeft - paddingRight`. When it is `<= 0`
  (first bind, view not measured yet) the plugin **skips**, falling back to the
  invalidator path — never invent a width (e.g. from display metrics or
  `maxWidth`), or the table would be laid out to a wrong column width.
- The scratch paint must be `set()` from `textView.getPaint()`; the cell text is
  a nested `StaticLayout` built from it, so a default `TextPaint` would measure
  with the wrong size / density / color.
- The pre-measure canvas is a 1x1 scratch `Bitmap`: only widths and layouts
  matter, the drawn pixels are discarded. Do not try to reuse a real view canvas.
- This is a *flicker / layout-stability* fix only: no content, span, theme or
  `TableTheme` value changes. Do not "also" tune cell padding or border width
  here.

### Table Row Background (`NovaTableTheme`)

`TablePlugin` is created through `NovaTableTheme.createPlugin(context)` on all
three Markwon instances (`MessageAdapter#markwon`, `#userMarkwon`,
`AboutActivity`), **not** `TablePlugin.create(context)` directly.

Why: Markwon's default zebra stripe paints the odd rows with
`textColor × TABLE_ODD_ROW_DEF_ALPHA (22)`. On the AI bubble (`#E0E0E0`) that
lands on exactly `#CCCCCC` - the same value as `code_block_bg`, i.e. the
inline-code chip color. Row 3 (the first odd data row, header counts as row 1)
therefore swallowed every inline code chip inside it: the chip really was
drawn, it just had the same color as the row behind it.

So there is **no zebra striping at all**: all rows keep the bubble background
and the inline-code chip is the only tinted block inside a table.

Rules to keep when touching this code path:

- `TableTheme`'s `0` is the "use the default" sentinel
  (`applyTableOddRowBackgroundColor` falls back to the alpha-22 stripe), so
  `tableOddRowBackgroundColor(0)` does **not** disable it. `NovaTableTheme`
  passes `0x00FFFFFF` - a non-zero int with alpha 0 - which walks past both the
  sentinel check and `TableRowSpan#draw`'s `paint.getColor() != 0` guard while
  painting nothing visible.
- Do not build the theme with `TablePlugin.create(ThemeConfigure)`: that factory
  starts from `new TableTheme.Builder()` (not `buildWithDefaults`), which zeroes
  `tableCellPadding` and reverts `tableBorderWidth` to `-1`. Use
  `TableTheme.buildWithDefaults(context)` explicitly (this is what
  `NovaTableTheme` does).
- Do not "fix" the collision by nudging colors instead
  (a different `code_block_bg`, a different stripe alpha): both values come from
  the same grey ramp, so they will collide again as soon as either is tuned.
  The stripe is redundant decoration - the table already has 1dp borders.
- `tableEvenRowBackgroundColor` / `tableHeaderRowBackgroundColor` stay at their
  defaults (transparent). Do not give the header a fill: the header row is
  faked bold and a fill would again compete with the inline-code chip.
- This does not touch the pre-measure timing: `TablePremeasurePlugin` still has
  to be registered **before** whatever `TablePlugin` instance is added (see the
  section above), and row background colors play no part in it.

### Code Block Syntax Highlight (`NovaSyntaxHighlight` / `SyntaxLanguages`)

Code blocks are highlighted by Nova's own `io.noties.markwon.syntax.SyntaxHighlight`
implementation, **not** by `io.noties.markwon:syntax-highlight` + Prism4j:

```
FencedCodeBlock / IndentedCodeBlock
  └─ CorePlugin#visitCodeBlock
       └─ configuration().syntaxHighlight().highlight(info, code)
            ├─ SyntaxLanguages#resolve(info)  -> Language or null
            └─ NovaSyntaxHighlight#tokenize   -> SpannableStringBuilder
                 comment / string / number / keyword / function / key / tag
                 -> ForegroundColorSpan (one color per token class)
```

Wiring: `configureConfiguration(...)` -> `builder.syntaxHighlight(...)` on **all
three** Markwon instances (`MessageAdapter#markwon`, `MessageAdapter#userMarkwon`,
`AboutActivity`). Two palettes: AI bubble / cards follow the theme
(`syntax_*` in `values/` + `values-night/`), user bubbles use light inks on the
blue bubble (`syntax_user_*`), because a dark ink on the blue bubble is unreadable.

Rules to keep when touching this code path:

- Do **not** re-add the `io.noties.markwon:syntax-highlight` dependency and do not
  bring in `prism4j-bundler`: Prism4j ships no grammars, and the bundler is a 2019
  annotation processor (google-java-format 1.6) that does not work reliably on the
  JDK 17 CI. `SyntaxHighlight` itself lives in `markwon-core`, so the interface is
  available without that artifact.
- The tokenizer is a single forward pass with **no backtracking**: every branch
  advances the index, so it is O(n). It runs on every `setMarkdown`, i.e. every
  `PUBLISH_THROTTLE_MS` (80 ms) while a reply streams - never add regex scanning
  or anything that can go quadratic over the block.
- Match order inside the loop is load-bearing: block comment -> line comment ->
  string -> number -> identifier. Lua's `--[[` and HTML's `<!--` must hit the
  block-comment branch first, otherwise `--` would swallow the whole line.
- Long delimiters must be listed before short ones in
  `SyntaxLanguages.Language.strings` (`"""` / `'''` / `[[ ]]` before `"` / `'`),
  because `matchStringDelimiter` returns the first match.
- A single-line string stops at `\n` / `\r`. An unterminated quote (very common in
  model output) must not turn the rest of the block into one string-colored blob.
- Rust gets no `'` delimiter on purpose: lifetime annotations (`'a`) would be read
  as unclosed char literals.
- `info == null` (``` with no language) and any **unregistered** language return
  the code unchanged. Never guess a language - that is Markwon's default behaviour
  and keeps the output predictable.
- Keyword / constant lookup is exact and case-sensitive except for SQL
  (`caseInsensitive`): the vocabulary is stored lowercase and the token is
  lowercased before lookup.
- `true` / `false` / `null` (constants) are colored with the number color, matching
  what Prism's default theme does; identifiers followed by `(` are treated as
  functions, and a capitalized identifier as a type name.
- `keyColon` marks `key: value` shapes (JSON / YAML / CSS) - a **string** followed
  by `:` also takes the key color, which is why the string branch checks
  `nextNonSpaceSameLine(code, end) == ':'`.
- Markup (HTML / XML) tracks `inTag` / `expectTagName` state: the identifier right
  after `<` is the tag name, and identifiers followed by `=` inside a tag are
  attribute names. Nothing else gets colored.
- A token class whose color resolves to `0` must be left unspanned
  (`mark()` skips it) so the bubble's own text color shows through.
- Colors live in `values/colors.xml` and `values-night/colors.xml` **only**;
  `NovaSyntaxHighlight#create(context, userBubble)` is the single place that reads
  them. Do not hardcode a color inside the tokenizer.

### Reasoning Content Data Flow

Reasoning models expose a second text channel called `reasoning_content`,
separate from the answer `content`. The pipeline is:

```
GET /messages  ──────────────► MessageApi parses reasoning_content
                              (empty string -> null, message kept visible
                               even when content is empty)
GET /sessions/:id/stream ────► StreamEvent.reasoningContent
                              snapshot  -> StreamSnapshot.reasoningContent (authoritative seed)
                              delta     -> appended to ChatStreamHelper.reasoning buffer
                              done      -> final text (frozen tail, see below)
                              ChatStreamHelper.buildMessage() attaches reasoning
                              so streaming renders before the answer exists
```

Rules to keep when touching this code path:

- A message must stay visible when `content` is empty but reasoning is present
  (`Message.hasReasoning()`, `ChatMessage.hasReasoningContent()`).
- `Message.copy()` must copy `reasoningContent`; forgetting it makes the thinking
  text disappear after refresh.
- Reasoning is rendered with the AI message's Markwon instance, so its styling
  matches the answer body.
- DiffUtil comparison for `ReasoningItem` must include the "still thinking" flag,
  otherwise the title will not switch from `thinking…` to `thinking`.

### SSE `done` Freeze (no "reply blinks away" gap)

`done {complete:true}` only means the **server** persisted the reply. Nova still
needs two more round trips (`GET /sessions/:id` -> `GET /messages?since=N`) to
pull the official message into the list. Dropping the tail item on `done`
leaves a gap where neither the tail item nor the history message exists — the
whole reply vanishes for a moment and comes back (the "blink").

So `persisted=true` does **not** drop the tail item; it **freezes** it:

```
done(complete=true) ──► ChatStreamHelper#finishRound
                        applyDonePayload(event)  -- done's content / reasoning_content
                                                     are the authoritative full text
                                                     (overrides the delta buffer)
                        freezeTail()             -- buffer kept, tail Message marked
                                                    streamSettled=true, publish cancelled,
                                                    PERSIST_GRACE_MS timer armed
history arrives     ──► ChatActivity#fetchNewMessagesAndRestorePosition
                        "addedNew && streamingActive" -> clearStreamBuffer()
                                                     -- the ONLY normal release path
grace timeout       ──► frozenTimeoutRunnable      -- safety net, never coexist forever
new stream content  ──► releaseFrozen()            -- clears the already-persisted
                                                     buffer, new round takes over the
                                                     same tail item + stable key
empty snapshot      ──► keep the frozen tail (that snapshot only confirms the round
                        ended; clearing it reproduces the blink)
```

Rules to keep when touching this code path:

- Never drop the tail item on `done(complete:true)`. `persisted=false`
  (`aborted` / `complete:false`) is the opposite case: discard immediately,
  since that partial text will never enter history.
- `Message.streamSettled` must be treated as "thinking finished"
  (`MessageAdapter.isThinking`), otherwise the reasoning card stays on
  `thinking…` for the whole grace window.
- Freeze keeps the **same** stable key (`stream:<session>:content`), so
  DiffUtil reports a content update instead of delete + insert — that is what
  makes the hand-over visually seamless. Do not mint a new key for the frozen tail.
- `releaseFrozen()` must clear the buffer: the frozen round is already in
  history, so a new round's deltas would otherwise append onto it and get
  rendered twice (once in history, once in the tail).
- `publish()` must stay suppressed while frozen, or an in-flight publish would
  overwrite the settled snapshot and return the title to `thinking…`.
- Whichever release path runs (history arrived / grace timeout / new content),
  the frozen tail must never outlive `PERSIST_GRACE_MS` alongside the history
  message — that would render the reply twice.

### Reasoning Effort & Account Meters

Both live in `SessionSettingsActivity` (Material cards) and are independent of
Nova's own token usage numbers:

```
PUT /session/:id/reasoning   {"reasoning_effort": "low"|"medium"|"high"|null}
      SessionSettingsApi#setSessionReasoningEffort
      null (the "Default" spinner entry) clears it -> provider default depth
      204 ok / 400 unknown level / 404 no session / 409 session generating
      level is cached on Session.reasoningEffort (persisted by SessionManager)
      and re-seeded from session detail + StreamSnapshot.reasoningEffort

GET /quota[?provider=<name>][&refresh=true]
      QuotaApi#getQuota -> ProviderQuota (supported / meters / balance /
      label / age_ms / refreshing / failed)
      + QuotaMeter (label + percent)      -- subscription allowance windows
      + QuotaBalance (available / currency / total / granted? / topped_up?)
      server polls upstream asynchronously: first reply is often
      refreshing=true with meters=null -> short delayed retry
      refresh=true bypasses the server's 60s TTL
      supported=false OR 404 (older server)  -> hide the whole quota card
      failed=true with stale meters          -> keep meters, show stale hint
```

Two kinds of meters, one endpoint, one rhythm (mirrors the server's `chat.quota`):

| Meter | Declared by | Shape | Title example |
|-------|-------------|-------|---------------|
| Quota windows | provider `M.usage` | `[{ label, percent }]` | `5h 30% · 7d 50% · 1m 62%` |
| Account balance | provider `M.balance` | `{ available, currency, total, granted?, topped_up? }` | `¥110.00` |

A provider may declare one, the other, or both; `supported` means "at least one".
`refreshing` / `failed` / `age_ms` are per provider, not per kind - both kinds
are fetched together, so a client waiting on "anything still loading" is served
by one answer. When both are declared the windows win the title pill (they are
what actually stops a request) and the pill is rendered as one row per declared
window in the card - the window count comes from the provider (opencode_go
declares three: `5h` / `7d` / `1m`), never from a fixed list.

Rules to keep when touching this code path:

- Never treat `supported: false` / 404 as an error to show; the card is simply hidden.
- Empty-data checks use `ProviderQuota#hasData()` (meters OR balance), never
  `hasMeters()` - a balance-only provider (DeepSeek) has no windows at all, and
  `hasMeters()` would wrongly show the loading placeholder forever.
- Each meter renders through `item_quota_meter.xml` (icon / label / ProgressBar /
  percent, fixed column widths) so all window rows stay aligned however many the
  provider declares. The icon is picked by the window's unit: `ic_quota_clock` for
  hour windows (label contains `h` and is not `month`), `ic_quota_calendar`
  otherwise - so `7d` / `1m` both get the calendar.
- `QuotaMeter.percent` direction (used vs. remaining) is provider-defined - do
  not invert it; keep rendering identical to the Neovim statusline pill.
- Balance amounts stay the strings the endpoint wrote (`"110.00"`): never parse
  them into a numeric type, or trailing zeros vanish and the monospace column
  wobbles as the value changes. Currency symbol lookup mirrors the server
  (`CNY ¥ / USD $ / EUR € / GBP £ / JPY ¥`), unknown currencies fall back to the
  bare ISO code (`HKD 110.00`) instead of a missing glyph.
- `QuotaBalance.available` is forwarded, never inferred from the amount: DeepSeek
  uses it to say "calls are refused with 402", which must stay visible even while
  a topped-up amount is still printed. `false` keeps the amount on screen and
  turns the detail line into a warning.

### Account Balance Row (`item_quota_balance.xml`)

One row, laid out beside the window rows inside `ll_quota_meters`:

| Part | Content |
|------|---------|
| Left | 16dp wallet icon (`ic_quota_wallet`), same column as the window icons |
| Label | `Account Balance` |
| Amount | `¥110.00`, right-aligned monospace, `error` color when `available: false` |
| Detail | `Granted ¥100.00 · Topped up ¥10.00` (only the parts the server sent); `GONE` when empty, replaced by the refusal hint when `available: false` |

### Account Card Layout (`AccountAdapter` / `item_account.xml`)

Every account is its own **Material card** (`style="@style/Widget.Nova.Card"`,
6dp gap between cards) - the same card family as the settings pages (18dp radius
/ 4dp faint shadow / no stroke / `@color/ai_card_bg`). Never write
`cardCornerRadius` / `cardElevation` / `stroke` into this layout again; only the
margins and the inner composition belong there.

All cards share one structure (the current account is only marked with a badge,
never laid out differently):

| Part | Content |
|------|---------|
| Left edge | 4dp color bar - account tag color (account color > global setting) |
| Line 1 | Name + badge group (current-account / connection-status / 已禁用) + **enable switch** |
| Line 2 | Server URL |
| Line 3 | Last-used time (relative under 24h, `MM-dd` afterwards) |
| Right (row 3) | Star (set current; solid + disabled on the current account), pencil (edit), trash (delete) |

Row 1 is a `LinearLayout` with the name at `layout_weight="1"`, so the badge
group collapses to `GONE` and the name reclaims the space on its own - do not go
back to `ConstraintLayout` + `goneMarginEnd` chains here (the old layout needed
those patches because the name was anchored to a hideable badge).

#### Enable / disable (`Account#isEnabled()`, `AccountStore#setAccountEnabled`)

The whole feature is one boolean on `Account` plus a `MaterialSwitch`
(`account_enabled_switch`) on line 1:

```
Account.enabled              persisted in the same accounts JSON ("enabled")
AccountStore.setAccountEnabled(id, enabled)   -> boolean applied
AccountStore.getEnabledAccounts()             -> the only list for aggregation
```

Rules to keep when touching this code path:

- **Disabled != deleted.** `deleteOrphanSessions` keeps consuming the *full*
  account list (`getAccounts()`), never `getEnabledAccounts()`; disabling must
  leave local sessions, drafts, unread counts, trash snapshots and usage records
  untouched, so re-enabling brings the account back exactly as it was.
- What disabling actually changes is **aggregation and polling**:
  `SessionListActivity` filters the merged list by `getEnabledAccounts()` and
  `refreshAllAccountsSessions()` iterates that same list, so a disabled account is
  never requested again by the 5 s auto refresh (that is the point: an offline
  server otherwise costs a 30 s read timeout every round).
- **The default account must be enabled.** `setDefaultAccount` refuses a disabled
  account (early return, no `saveAccounts`), `setAccountEnabled(id, false)` hands
  the default role to the first still-enabled account, `deleteAccount` picks the
  next *enabled* account as successor, and `loadAccounts()` picks the first
  enabled account when no default id is stored. Never leave `currentAccount`
  pointing at a disabled account - every page builds its `ApiClient` from it.
- **The last enabled account cannot be disabled**: `setAccountEnabled` returns
  `false` and the UI shows `account_keep_one_enabled` / `至少需要保留一个启用的账号`
  and re-binds the switch. Do not "fix" it by allowing zero enabled accounts.
- Enable state is read back from `json.optBoolean("enabled", true)` in **both**
  `loadAccounts()` and the two `importFromJson*` paths: old data (and old exports)
  have no field and must stay enabled rather than silently becoming disabled.
  `toJson()` / `saveAccounts()` both write it.
- `AccountAdapter` guards the switch with a `bindingSwitch` flag: `setChecked`
  during `onBindViewHolder` fires the listener, and without the guard every
  scroll would toggle the persisted state back and forth.
- The adapter renders the disabled state in three places at once: the status
  badge becomes `account_disabled_badge` (`已禁用`, grey palette), the star is
  disabled (`setEnabled(false)` + alpha 0.3) because a disabled account cannot be
  current, and the text/badge/icon content is faded to alpha 0.45. The color bar
  and the switch itself keep full alpha so they still read as active controls.
- `AccountManagerActivity#checkAllConnections` skips disabled accounts and
  `clearConnectionStatus` is called on disable - otherwise the "connection error"
  badge would paint over the `` 已禁用 `` badge the user deliberately asked for.
- Desktop mirrors this 1:1 in `AccountManagerPane` (a `ToggleButton` per row, the
  same `setAccountEnabled` rules, the same `已禁用` badge and opacity), and its
  `probeAllConnections` also skips disabled accounts.

#### Delete Confirmation (list page, edit page, desktop)

Deleting an account is **irreversible** and cascades to that account's local
sessions (`AccountStore#deleteAccount` -> `onAccountDeleted` -> `SessionHook`), so
no entry point deletes on the first tap:

```
AccountManagerActivity#onDeleteClick (trash on the row)  -> AlertDialog
AccountEditActivity#showDeleteConfirmDialog (editor)     -> AlertDialog
AccountManagerPane#delete (desktop)                      -> Alert(CONFIRMATION)
    title   = delete_account_title
    message = delete_account_confirm_message (%1$s = account name)
    positive = delete (删除)          negative = cancel
```

Rules to keep when touching this code path:

- **Every** delete entry point asks first - the row trash in
  `AccountManagerActivity`, the delete button in `AccountEditActivity`, and the
  desktop `AccountManagerPane#delete`. A path that deletes directly is the bug
  this was fixed for.
- The message names the account **and** states that the account's local sessions
  are deleted with it (`AccountEditActivity#resolveDeleteTargetName()` resolves
  the name: saved account's `getDisplayName()` -> the name field -> the host, so
  the dialog never renders an empty 「」).
- The old `delete_account_confirm` ("确定要删除此账号吗？") string is gone from both
  `values/strings.xml` and `values-en/strings.xml`; the format string lives in
  `strings_account.xml` / `values-en/strings_account.xml`
  (`delete_account_confirm_message`, `%1$s` placeholder). Do not re-add the old
  key - one dialog text, one place.
- `AccountManagerActivity#deleteAccount(account)` is the real delete and runs only
  from the positive button: it removes the account, calls
  `adapter.clearConnectionStatus(accountId)` (page-level probe result must go with
  the account, or re-importing the same id inherits the old 连接异常 badge),
  reloads the list and toasts `account_deleted`.
- Cancelling touches nothing: `setNegativeButton(getString(R.string.cancel), null)`
  / `ButtonType.CANCEL` returns before any state mutation.
- Desktop keeps the same wording through `DesktopStrings` (`删除账号`,
  `删除账号「{0}」？该账号的本地会话也会一起删除。`).

Connection status is not persisted: `AccountManagerActivity` probes every
**enabled** account once with `ServerApi#testConnection` (`GET /sessions`) on
load / list change and pushes the result into
`AccountAdapter#setConnectionStatus` (`STATUS_UNKNOWN` / `STATUS_CHECKING` /
`STATUS_CONNECTED` / `STATUS_ERROR`). `STATUS_UNKNOWN` hides the badge, and the
badge group collapses to `GONE` when both badges are hidden so the name can span
the full row.

### Server Address Parsing (`ServerAddress`)

An account stores **host + port + scheme**, and the URL is built from all three.
The historical rule was "port 443 means https, everything else means http", which
had two traps the user can walk straight into from the editor:

```
服务器地址: https://chat.example.com     端口: (留空)
   -> old: host = "https://chat.example.com", port = 8080
           getUrl() = "https://https://chat.example.com:8080"   -- never connects
   -> 「测试连接」still succeeded, because that path stripped the prefix itself
```

```
端口 443 不只是默认值，它是旧代码决定走 https 的唯一依据；
端口留空不会变成 443，而是落回 8080，同样是 http://。
```

`net.wsdjeg.nova.ServerAddress` (in `:core`) is now the single place that turns
user input into `(host, port, scheme)` and back into a URL:

| Rule | Behaviour |
|------|-----------|
| `https://host` in the address box | scheme is **parsed and kept** in `Account.scheme`, host keeps only the bare name - no more `https://https://host` |
| `host:port` typed into the address box | parsed like a port field (wins over the empty port box) |
| port box empty + `https://host` | port = **443** (fronted domain), `http://host` -> **80**, bare host -> 8080 |
| port box non-empty | wins over everything else |
| URL formatting | default port of the scheme is never written (`https://host`, not `https://host:443`); 443 still implies https so old data keeps working |

```
Account.getUrl()                 -> ServerAddress.format(host, port, scheme)
AccountStore#loadAccounts        -> repairLegacyAddress()  (host 里残留的 scheme / :port 被剥掉)
AccountEditActivity#saveAccount  -> ServerAddress.parse(host, portStr)
AccountEditActivity#testConnection -> address.getUrl()   (与保存同一份解析结果)
AccountEditorPane#applyTo        -> ServerAddress.parse(host, portText)
SettingsStore#getFullUrl         -> ServerAddress.parseUrl / parse
ServerApi.testConnection / ProviderApi.getProviders (static, 只拿到最终地址)
                                 -> ServerAddress.normalizeBaseUrl(url)
```

Rules to keep when touching this code path:

- **Never concatenate a scheme again.** `"http://" + url` / `"https://" + url`
  is exactly what produced `https://https://host` (both static APIs and
  `SettingsStore#getFullUrl` did it). Everything goes through `ServerAddress`.
- **`scheme` only holds what the user really wrote** (`null` when nothing was
  written, and `getUrl()` then falls back to the port rule). Never "fix" a port
  by writing a scheme, and never compute a scheme and store it - the port rule
  must keep working for the data that already exists.
- **The port box must stay empty by default** (`activity_account_edit.xml`,
  `AccountEditorPane#load(null)`). A pre-filled `8080` means "empty" is
  impossible to express, so an `https://host` user is forced to
  `http://host:8080`. The hint is `port_hint` /
  `留空按协议默认` - do not put a number back there.
- **Saving and 「测试连接」 must use the same parse result** (`parseAddress()` on
  Android, `applyTo(probe)` on desktop). The old bug was that the test path
  stripped the scheme and succeeded while the saved value kept it and failed -
  a green test followed by an unreachable server. Do not re-add a separate
  normalisation step in the test path.
- `ServerAddress#normalizeBaseUrl` (used by the two static entry points that
  only receive a finished URL) strips `https://https://` and missing schemes but
  **keeps the innermost scheme** - the outer one is the fabricated layer (from
  the port rule), the inner one is what the user typed. Keeping the first layer
  would silently downgrade `https` to `http`. It also keeps a sub-path (reverse
  proxy mounting) and only trims trailing slashes.
- `AccountStore#loadAccounts` repairs legacy rows in place (`repairLegacyAddress`)
  and the two `importFromJson*` paths do the same, so an account saved by an old
  build starts connecting again **without** the user re-editing it. The repair is
  idempotent for a clean host - call it unconditionally.
- The legacy repair only rewrites the port when the scheme is `https` **and** the
  saved port is still the 8080 placeholder. `http://host` + 8080 is a plausible
  real setup (chat.nvim defaults to 8080), so rewriting it would break working
  accounts - leaving one account to be fixed by hand is the lesser evil.
- `isHostExists` comparisons use the bare host (`ServerAddress#normalizeHost`):
  without that, importing an old export whose host is `https://host` imports the
  same server a second time.
- `AccountEditActivity` / `AccountEditorPane` show the scheme back in the host
  field only when it disagrees with the port rule (`ServerAddress#displayHost`),
  e.g. `https://host:8443`. Otherwise the field keeps the bare domain, and saving
  a round does not silently drop the scheme.
- `:app` and `:desktop` share this one class on purpose: the parsed
  `(host, port, scheme)` decides where both clients connect. Never fork the rule
  into a client-side helper.

### WeChat Login Entry (per account)

WeChat credentials live on the **server** behind an account (`POST /weixin/credentials`),
so the login state is per account, never per device. The entry therefore belongs to
`AccountEditActivity`, not to the global app settings:

```
AccountEditActivity  ──► ll_weixin_section (VISIBLE only in edit mode)
                         btn_weixin_login -> openWeChatLogin()
                         intent.putExtra(WeChatLoginActivity.EXTRA_ACCOUNT_ID, accountId)
WeChatLoginActivity  ──► resolveAccount(): EXTRA_ACCOUNT_ID -> AccountManager#getAccountById
                         falls back to getActiveAccount() when the extra is absent
                         new ApiClient(account.getUrl(), account.getApiKey())
                         toolbar subtitle shows the account name
```

Rules to keep when touching this code path:

- `SettingsActivity` / `activity_settings.xml` must stay free of any WeChat entry -
  a global button silently targets whichever account happens to be active, which is
  wrong as soon as a second account exists.
- `WeChatLoginActivity` must never assume the active account: always resolve the
  account through `EXTRA_ACCOUNT_ID` first, and keep the `getActiveAccount()`
  fallback only so an old caller (or a restored intent) still works.
- The section is hidden in "add account" mode: a brand-new account has no
  `account_id` yet and no saved server address to log in against. Saving the
  account and re-entering edit mode reveals the entry - do not try to log in
  before the account exists.
- `EXTRA_ACCOUNT_ID` is the same string key the other account-scoped intents use,
  so it must not be renamed to something WeChat-specific.

### Lark User Authorization Entry (per account)

Lark (Feishu) user authorization lives on the **server** behind an account
(`{storage_dir}/integration/lark_user.json`), so the entry is a second
per-account section in `AccountEditActivity` right next to WeChat:

```
AccountEditActivity  ──► ll_lark_section (VISIBLE only in edit mode)
                         btn_lark_login -> openLarkLogin()
                         intent.putExtra(LarkLoginActivity.EXTRA_ACCOUNT_ID, accountId)
LarkLoginActivity    ──► resolveAccount(): EXTRA_ACCOUNT_ID -> AccountManager#getAccountById
                         falls back to getActiveAccount() when the extra is absent
                         new ApiClient(account.getUrl(), account.getApiKey())
```

Unlike WeChat (QR image + phone confirmation), consent happens on the Feishu
site, so the server hands back an `authorize_url` instead of a QR code and the
code travels back in a second request:

```
GET  /lark/login/status  first call starts the flow, returns authorize_url
                         later calls return the current state
POST /lark/login/code    submit the `code` from the redirect (202, token
                         exchange runs in the background)
GET  /lark/login/status  poll until confirmed / failed
DELETE /lark/credentials forget the stored user authorization
```

States: `wait` → `exchanging` → `confirmed`, with `failed` (retryable),
`connected` (a token is already stored, no flow starts) and `config_error`
(`integrations.lark.app_id` missing) as terminal answers.

Rules to keep when touching this code path:

- `authorize_url` is valid for 5 minutes (`is_fresh`). When `is_fresh` is
  `false`, drop the cached URL and show that the link expired - the next status
  poll reissues a fresh one. Never offer an expired URL for opening.
- `POST /lark/login/code` answers `202` **before** the token exists, so the
  success callback only means "accepted": resume polling
  (`ensurePolling()`) instead of declaring success. A `400` carries the server's
  reason (missing `app_secret`, `curl` unavailable) and must be shown verbatim.
- The `code` field accepts a bare code or the whole redirect URL (the server
  extracts the `code=` parameter), so the input field takes URI text - do not
  try to parse the code client-side.
- `DELETE /lark/credentials` clears the **user** authorization only; the bot's
  `tenant_access_token` comes from `app_id` / `app_secret` in the config and
  keeps working - do not describe the action as "logging out the bot".
- `redirect_uri` must be registered in the Feishu admin console (Security
  Settings → Redirect URLs) or the consent page fails with `20029`. The default
  is `https://localhost/callback`; `LarkLoginActivity` surfaces the server's
  value from the status response so the mismatch is visible.
- Same rule as WeChat: no global entry in `SettingsActivity`, and
  `EXTRA_ACCOUNT_ID` keeps the shared `account_id` key.

### Chat Toolbar Session Info (collapsible)

`activity_chat.xml` embeds the session info inside the Toolbar, but only the two
collapsed rows are visible by default: the title plus a **model · reasoning effort**
summary line. Everything else (provider · model, cwd, token usage) lives in a detail
block behind a tap:

| Part | Id | Content | Visibility |
|------|----|---------|------------|
| Title row (collapsed) | `ll_session_summary_row` | `tv_session_title` (title, no arrow) | always visible |
| Collapsed summary | `tv_session_summary_meta` | `model · 思考强度` | visible while collapsed, `GONE` when expanded |
| Detail block, row 2 | `ll_session_meta` | `tv_session_provider` · `tv_session_meta_sep` · `tv_session_info` (model) | `GONE` by default |
| Detail block, row 3 | `tv_session_path` | cwd path | `GONE` by default |
| Detail block, row 4 | `ll_session_usage` | `tv_session_usage_tokens`, `tv_session_cache_hit` | `GONE` by default |

The **title is the most important thing in the toolbar and is always visible** -
never put it (or anything else the user needs to identify the session) inside the
collapsed-by-default detail block.

```
tap anywhere on ll_session_summary_row   ──► ChatActivity#toggleSessionInfoExpanded()
tap anywhere OUTSIDE the title row       ──► ChatActivity#dispatchTouchEvent
                                             (ACTION_DOWN + !isPointInsideView)
                                             setSessionInfoExpanded(false)
        ChatActivity#setSessionInfoExpanded(boolean) -> applySessionInfoExpanded()
          ll_session_detail        -> VISIBLE / GONE
          tv_session_summary_meta  -> GONE when expanded (the same model value
                                      already lives in ll_session_meta row 2)
          applySessionTitleAppearance()
            collapsed -> theme toolbar titleTextAppearance (same as other pages)
            expanded  -> 16sp bold (this page's original title style)
```

Rules to keep when touching this code path:

- The collapsed title row owns the title **plus exactly one summary line**
  (`tv_session_summary_meta` = `model · 思考强度`, built in
  `ChatActivity#updateSessionMetaDisplay()` / `formatReasoningEffortLabel`). Nothing
  else is allowed back into `ll_session_summary_row` - the token usage summary
  (`ll_session_usage`) used to sit there inline and has moved into the detail block.
- `tv_session_summary_meta` is **hidden while expanded**: row 2 of the detail block
  already renders the model, so showing the summary line again would print the same
  value twice. `applySessionInfoExpanded()` is the only place that flips it, and the
  expand state must keep driving it (never make it unconditionally visible).
- The reasoning-effort label maps `low` / `medium` / `high` to
  `R.string.reasoning_effort_low` / `_medium` / `_high` and falls back to
  `_default` (empty string = clear the session override, follow the provider
  default). Same vocabulary as the `SessionSettingsActivity` spinner - do not invent
  a second wording, and do not translate the protocol tokens.
- `currentReasoningEffort` is seeded from the local `Session` at open time and
  re-synced from `GET /session/:id` (`refreshSessionStatus`,
  `refreshSessionStatusForIncrementalRefresh`) and from the session settings result
  (`updateSessionInfoFromResult`). It is only a display value - the send path never
  reads it.
- Detail block row order is fixed: `ll_session_meta` (provider · model) ->
  `tv_session_path` (cwd) -> `ll_session_usage` (tokens + ⚡ cache-hit ratio). Each
  row carries one kind of information, so `ll_session_meta` / `tv_session_meta_sep`
  exist again as the provider · model line - do not fuse provider and model back
  into one TextView, and do not add a third separator elsewhere.
- Inside `ll_session_meta`, `tv_session_provider` is `wrap_content` (display names
  are short) while `tv_session_info` takes the remaining width with
  `layout_weight="1"` and ellipsizes at the end; the separator is its own TextView
  (`tv_session_meta_sep`) so neither text has to be prefixed with "·".
- `ll_session_title_row` still does not exist - the title lives directly in
  `ll_session_summary_row` and spans the full row (no arrow, no direction glyph).
  `ll_session_summary_row` is a vertical `LinearLayout` (title above the summary
  line); do not make it horizontal again.
- There is **no expand/collapse arrow** on the title row: `iv_session_info_toggle`
  was removed together with `R.string.session_info_expand` / `_collapse`. Expanding
  is "tap the title row anywhere", collapsing is "tap anywhere else" (message list,
  input box, send button ...); the only feedback is the detail block itself plus the
  title text size. Do not re-add a chevron `ImageView` to the title row.
- Title text size is state-dependent, driven by
  `ChatActivity#applySessionTitleAppearance()` (called from
  `applySessionInfoExpanded()`):
  - collapsed (default) -> resolve the theme's `toolbarStyle` ->
    `titleTextAppearance` and apply it via `tv_session_title.setTextAppearance(...)`,
    so the chat title matches the Toolbar title of every other page. Never hardcode
    a size for the collapsed state in the layout - the 22sp in `activity_chat.xml`
    is only a preview / fallback when the appearance cannot be resolved.
  - expanded -> 16sp bold (this page's original title style). Keep that pair
    together; do not change one without the other.
  - `tv_session_title.setTextColor(Color.WHITE)` is re-applied after switching the
    appearance, because `setTextAppearance` also resets the text color.
- Collapsing happens on `ACTION_DOWN` in `dispatchTouchEvent` and never consumes the
  event, so tapping the input box collapses the block *and* focuses the input in one
  gesture. `isPointInsideView` compares `getRawX/getRawY` against
  `getLocationOnScreen` - do not mix them with `getX/getY` (view-local coords).
- `ll_session_usage` keeps its `GONE` when `usageTotalTokens <= 0` and the ⚡ item
  stays `INVISIBLE` (not `GONE`) at 0% so the token digits never shift sideways.
  The usage summary is the same widget as before - do not branch on the expand state.
- Expand/collapse is visibility only: no refetch, no data mutation. Every value in
  the detail block is kept up to date by `updateSessionMetaDisplay()` regardless of
  the current expand state, so opening it never shows stale text.
- The expand state is not persisted (per-screen field). Do not write it into
  `SettingsManager`: a collapsed-by-default toolbar is the intended default for
  every session.
- Because the detail block is a child of the toolbar, expanding it grows the toolbar
  height; `rv_messages` is `layout_below="@id/toolbar"` and re-lays out on its own -
  do not pin the toolbar height.

### Provider Display Name (`display_name`)

`GET /providers` returns an optional `display_name` next to each module `name`.
The **module name stays the primary key on every path**: it is what a session
stores, what `api_key` / key rotation / quota cache are keyed by, what
`PUT /session/:id/provider` expects, and what `GET /quota?provider=` takes.
`display_name` only affects rendering.

```
GET /providers ──► ProviderApi#getProviders parses display_name
                   Provider(name, displayName, models) -> getDisplayName()
                   falls back to the module name when absent / empty
Provider.toDisplayNameMap(providers) -> Map<module, display> (differing entries only)
      SettingsManager#saveProviderDisplayNames(accountId, map)
      SettingsManager#getProviderDisplayName(accountId, module)
      cache is per account, 10 min TTL (SettingsManager#isProviderDisplayNamesStale)
```

The three rendering points all redraw the module name through that cache:

| Location | How |
|----------|-----|
| Session list row, line 2 | `SessionAdapter` -> `settingsManager.getProviderDisplayName(accountId, provider)` |
| Chat toolbar provider row (expanded detail block) | `ChatActivity#updateSessionMetaDisplay()` |
| Session settings Provider spinner | `ProviderLabelAdapter` (data list keeps module names) |

Rules to keep when touching this code path:

- Never write a display name back into `Session.provider`, a spinner data list, or any
  request parameter - only the adapter's rendered text changes.
- `ProviderLabelAdapter` keeps `providerNames` as module names, so
  `providerNames.get(position)` stays a valid value for `PUT /session/:id/provider`
  and `GET /quota?provider=`.
- `SettingsManager` stores only entries whose display name differs from the module name,
  so a server without `display_name` keeps the cache empty and falls back naturally.
- A failed `GET /providers` must degrade silently to the module name; the display-name
  cache never blocks, retries, or shows an error.

### Server Log Incremental Polling (`GET /logs?after=N`) & Backward Paging (`before=N`)

`GET /logs` is a cursor API: `after` / `before` are both **line numbers** in the
raw runtime log buffer, and every answer reports `total` / `next` (both the raw
buffer size), `prev` (where the next older page starts) plus `reset` when the
cursor was invalidated.

```
GET /logs?after=120&level=warn
  -> { "logs": [...], "count": n, "total": 137, "next": 137, "prev": 21 }
     filters narrow the returned lines, never the cursor
GET /logs?before=1101&tail=100          <- scroll up: the last 100 lines before
  -> { "logs": [...], "total": 1200, "prev": 1001 }   prev == 0 -> top reached
DELETE /logs -> cursor invalid -> next answer carries "reset": true
```

`ServerApi#getLogs(level, name, tail, after, before, callback)` answers a
`LogsPage`
(`logs` / `count` / `total` / `next` / `prev` / `reset` / `cursorSupported`).
`ServerLogActivity` keeps the cursors and lets `applyPage(LogsPage)` merge the
**forward** direction:

| Situation | Behaviour |
|---|---|
| first load / cursor lost (`logCursor < 0`) | `adapter.setData(...)` full replace |
| `reset: true` (log cleared / truncated) | `adapter.setData(...)` full replace |
| no `next` in the answer (old server) | `cursorSupported = false` -> full polling each round |
| otherwise | `adapter.appendData(...)` -> `notifyItemRangeInserted` |

Rules to keep when touching this code path:

- Never derive the cursor from timestamps or content: log lines carry only
  `[ HH:MM:SS:mmm ]` (no date) and repeat, so content matching is ambiguous.
  Only `next` from the previous answer is a valid cursor.
- Filters (`level`, `name`, `tail`) do not move the cursor, so a filtered client
  still advances. That is also why changing the level chip has to call
  `requestFullReload()`: the list still holds lines from the old filter.
- `requestFullReload()` bumps `requestSeq` and releases the in-flight lock, so a
  late answer computed with the old params can never overwrite the list or write
  a stale cursor back.
- `DELETE /logs` invalidates the cursor on the client side too: clear the list,
  drop the cursor, reload. Do not rely on `reset` alone - if the log grows past
  the old cursor after the clear, the server accepts it as valid and the client
  silently loses the head of the new backlog.
- `appendData()` is capped by `ServerLogAdapter#MAX_ITEMS` (2000): the list only
  grows while the screen stays open, and trimming from the head forces a full
  `notifyDataSetChanged()`.
- `sameContent()` compares every line, not just the first and last: two different
  filter results can share count, head and tail.
- **A full load (`after < 0`) must carry `tail`, and only a full load.** Both
  clients send `tail=INITIAL_TAIL_LINES` (100) when `after < 0`, and `tail=0`
  once the cursor is aligned. A first load with `tail=0` asks the server for the
  **whole** runtime buffer - a log that has been running for days is tens of
  thousands of lines, and pulling that into a `RecyclerView` / `ListView`
  freezes the page. The opposite mistake is just as bad: putting `tail=100` on a
  cursor poll silently drops the middle of a burst that grew more than 100 lines
  between two rounds.
- `tail` is a *filter*, not a cursor input: `next` is still the raw buffer size,
  so a `tail=100` first screen aligns the cursor to the very end and the next
  poll (no `tail`) picks up from there with nothing lost. This is why the tail
  value never needs to be stored or echoed back.

#### Backward paging (scrolling up, `before=N`)

`prev` is the cursor for the opposite direction: the raw line number the answer
starts at. It is **independent of `after`** - the same endpoint serves both, and
`prev` is only meaningful for a `tail`-limited window.

```
first load       GET /logs?tail=100        -> prev = total - 100 + 1 (0 if the answer reaches line 1)
scroll up        GET /logs?before=<prev>&tail=100 -> new logs are PREPENDED, prev = new cursor
prev == 0        top reached: stop requesting
reset: true      buffer cleared / truncated -> drop local list, restart from this answer
```

| Situation | Behaviour |
|---|---|
| `reset: true` | server log was cleared / truncated: clear the shown lines, start over from this answer, rebase **both** cursors |
| `prev == 0` | top reached (also when `logs` is empty): show "top of log" and **stop** requesting |
| `prev > 0` | continue with `prev` as the next `before` |
| `count < 100` with `prev > 0` | normal: `level` / `name` filtered the middle out, keep paging |

Rules to keep when touching this code path:

- **`prev == 0` is the only stop condition.** `logs` empty + `prev == 0` is
  "no hit in this window and nothing older" - treating it as "retry" is exactly
  the infinite-request loop. `prev` decreases monotonically, so the loop
  terminates.
- **Never use `after` for scrolling up.** `after` is the forward (newer) cursor
  and goes with `next`; a scroll-up request sends `before=<prev>&tail=<page>`
  with no `after` at all.
- **`prevCursor` must not be overwritten by a forward poll.** A delta answer's
  `prev` is the start of *its* new window, unrelated to the older head we have
  already loaded - writing it back moves the scroll-up cursor to a wrong row.
  Only the full-replace paths (`logCursor < 0` / `reset` / old server) reseed it.
- Prepending must keep the visible row in place: capture the first visible item
  index + its top offset before, then scroll to `anchor + inserted` afterwards
  (`scrollToPositionWithOffset` on Android, `scrollTo` on desktop). Skipping
  this makes the list jump to the newly inserted rows.
- `MAX_ITEMS` trimming depends on the direction: `appendData` trims from the
  **head**, `prependData` trims from the **tail**, and a full replace (`setData`
  / `replaceAll`, which receives the newest window) trims from the head too.
  Trimming from the head after a prepend throws away exactly the page the user
  just scrolled to.
- Android triggers a page when `findFirstVisibleItemPosition() == 0` (a `-1`
  means "not laid out yet", do not fire); desktop listens on the ListView's
  vertical `ScrollBar` (`lookupAll(".scroll-bar")`, looked up lazily because the
  skin is installed on first layout) and fires when its value drops to 0. Both
  throttle with `MIN_LOAD_OLDER_MS` (300 ms) - scroll events arrive every frame.
- The scroll-up request must **not** be blocked while a forward poll is in
  flight: the two directions are independent requests (append at the tail vs.
  prepend at the head), and blocking on `loading` just drops the trigger that
  happened to land on a 3 s poll.
- If the answer still leaves the list unable to scroll (fewer lines than one
  screen, or a page mostly filtered away), schedule another page after a short
  delay (`~200 ms`, past the throttle window) - the user cannot scroll to
  trigger it.
- Both clients show `serverTotal` (`total`) in the stats line next to the number
  of loaded lines: `total` is the whole buffer, not the returned window.

### Image Attachments (`images` on `POST /`)

Images are **path references, not bytes**. The server only reads local files
(`allowed_path` checked, remote URLs rejected), so a picture has to be uploaded
first and then referenced by the path that upload answered:

```
POST /session/:id/upload?path=images/a.png   (raw binary body)
  -> { "path": "images/a.png", "full_path": "/…/images/a.png", "size": 1234 }
POST /        { "session": "…", "content": "…", "images": [ { "path": "images/a.png" } ] }
GET /messages -> message.images = [ { "path": "…", "media_type": "image/png" } ]
```

Client pipeline:

| Stage | Where |
|---|---|
| pick + upload | `ChatUploadHelper` (`pickImage` / `handleImageResult`) |
| keep the returned path | `ChatUploadHelper.UploadListener#onImageUploaded` -> `ChatActivity#onImageUploaded` |
| pending list + chip row | `ChatActivity#pendingImages` / `hs_attachments` / `ll_attachments` |
| send | `ChatApi#sendMessage(sessionId, content, images, cb)` -> `images: [{path}]` |
| read back | `MessageApi#parseMessage` -> `ChatMessage.images` -> `Message.images` |
| render | `MessageAdapter#bindMessageImages` (`ll_message_images`) |
| pixels | `FileApi#download` (`GET /session/:id/file?path=`) -> `SessionImageLoader` |
| share entry | `ShareActivity` uploads, then passes `EXTRA_PENDING_IMAGES` / `_MIMES` |

Rules to keep when touching this code path:

- **Never drop the path the upload returned.** `UploadListener` fires per
  successful upload and the path accumulates into `pendingImages`; the old
  behaviour (toast only, path discarded) is exactly why Nova could upload a
  picture but never send it.
- `content` may be empty when `images` is non-empty (server rule: at least one of
  the two). Every emptiness check on the send path must consider both: the send
  button state, `sendMessage()`, `Message#shouldDisplay()`,
  `ChatMessage#hasDisplayableContent()`, `MessageAdapter#appendMessageItems`.
- A pure-image message draws **no text bubble**: `bindMessageViewHolder` hides
  `messageText` when content is blank but images exist, so no empty rounded chip
  is left behind.
- `pendingMessages` / `messagesInPool` keys come from
  `buildPendingKey(content, images)`, and the pending stable key includes the
  image paths: two pure-image turns share the same (empty) content and would
  otherwise collide.
- Bubble images render as a **thumbnail** (`ImageView`) once pixels arrive, with
  the file-name chip (`image_ref_user_bg` / `image_ref_bot_bg`) kept underneath as
  the placeholder / fallback: when `GET /session/:id/file` answers 404 (endpoint
  not deployed) / 403 / network error, the chip stays visible, so the bubble is
  never blank. `contentDescription` keeps the full path.
- `media_type` is optional and may be omitted or normalised by the server, so
  pending <-> server matching compares **paths only** (`ImageRef.pathsEqual`);
  `ImageRef.listEquals` (which includes media_type) is for DiffUtil only.
- The attachment chip bar is its own row (`hs_attachments`) above `ll_input_row`
  and is `GONE` when empty, so the input area keeps its original height when no
  image is attached - never put chips inside the input row.
- `ChatActivity#sendMessage()` refuses to send while `uploadHelper.isUploading()`:
  the paths have not arrived yet, so sending now would silently drop the batch.

### Bubble Image Thumbnails (`GET /session/:id/file`)

`message.images` carries only `{path, media_type}` - no bytes, no URL. To draw a
thumbnail the client reads the file back through the session file endpoint:

```
GET /session/:id/file?path=images/a.png    X-API-Key: <key>
  200 raw bytes (+ Content-Type / Content-Length / ETag / Last-Modified)
  400 no path   403 traversal or outside allowed_path   404 session/file gone
  413 over image.max_bytes (same limit as POST /)
```

```
ChatActivity#onCreate ──► new SessionImageLoader(this, apiClient.getFileApi(),
                            sessionId, apiClient.getBaseUrl())
adapter.setImageLoader(imageLoader)     -- null => chip only (degrade)
adapter.setOnImageClickListener(...)    -- full-screen preview on tap
MessageAdapter#bindMessageImages        -- chip (placeholder) + ImageView (thumb)
SessionImageLoader#load(path, cb)       -- memory -> disk+ETag -> endpoint
ChatUploadHelper#onImageUploaded(path, mime, sourceUri)
                                        -- sourceUri registered via putLocalUri
```

Cache layers:

| Layer | Key | Purpose |
|---|---|---|
| memory `LruCache` | `baseUrl` + `sessionId` + `path@maxPx` | zero-latency scrolling |
| disk `cacheDir/img_cache/<sha256>.bin` + `.etag` | same prefix + path | survives restart; `If-None-Match` -> 304 skips re-download |
| failure memo (60 s) | path | a 404 path is not re-requested by every rebind |

Rules to keep when touching this code path:

- **Pending images must preview from the local `Uri`.** `UploadListener` passes
  the picked `Uri` through, `putLocalUri()` registers it, and the loader decodes
  it locally before touching the network. Dropping that `Uri` makes a just-sent
  picture wait for a round trip (or stay a chip when the endpoint is missing).
- The `ImageView` starts `GONE` and the chip stays visible underneath. Only a
  successful decode swaps them; any failure (`httpCode` 404 / 403 / network) leaves
  the chip, so the bubble is never an empty box.
- `load()` is asynchronous with the callback on the main thread; the same
  `path + maxPx` request is merged (`inFlight`), so a fast scroll cannot fire the
  same download twice. Do not call `FileApi#download` from the UI thread - it is
  a blocking call.
- `memoryCache` is keyed with `maxPx`: thumbnails (160dp) and the full-screen
  preview (screen width) must not evict each other's entry.
- The disk cache prefix includes `baseUrl` + `sessionId`: two accounts (or two
  sessions with `images/a.png`) must never share one cache entry.
- `load()` never retries on its own; after the 60 s failure memo expires the next
  bind retries. Expanding a stale failure into an error dialog is out of scope.
- `shutdown()` runs in `ChatActivity#onDestroy`: it stops the executor and drops
  the memory cache, but keeps the disk cache (next launch still hits it).

### Server-Side Speech Recognition (`POST /asr`)

Voice input runs on the **server** (chat.nvim) and the phone only records. The
audio source is our own `AudioRecord` capture, because Vosk's `SpeechService`
owns the microphone itself and never exposes raw PCM:

```
ChatVoiceHelper#startVoiceInput ─► permission ok?
    int mode = SettingsManager#getVoiceInputMode()
    ├─ VOICE_LOCAL  ─► startLocalVoiceInput()          (no recording, no upload)
    ├─ VOICE_SERVER ─► canUseRemoteAsr(true)           (ignores the 404 memo)
    │                    true  ─► startRemoteAsr()
    │                    false ─► toast voice_asr_server_unavailable
    └─ VOICE_AUTO (default)
          ├─ canUseRemoteAsr(false) ─► ChatVoiceRecorder: AudioRecord 16kHz/mono/16bit PCM
          │                         stop() -> WAV (44-byte RIFF header)
          │                       AsrApi#transcribe -> POST /asr (raw WAV body)
          │                         200  { text, language, duration_ms }
          │                         404  no such endpoint  -> remember + fall back, silently
          │                         503  engine/model down -> show the server's error text
          └─ otherwise ─► local Vosk (model ready) / system RecognizerIntent
```

Voice-input mode is a **client-side, account-independent preference**
(`SettingsManager.VOICE_AUTO` / `VOICE_SERVER` / `VOICE_LOCAL`, key
`voice_input_mode`), set from the "Voice Input" card in `SettingsActivity`
(`spinner_voice_mode`) and read fresh on every `startVoiceInput()` so a change
takes effect without rebuilding the chat page.

Server contract (implemented in chat.nvim, Nova only consumes it):
`POST /asr`, `X-API-Key`, `Content-Type: audio/wav`, optional `?language=zh|en`,
optional `?engine=<name>`, raw WAV body;
`200 {text, language, duration_ms, engine}` (`text:""` is still a 200),
`400` empty/unparsable/unknown engine, `401` bad key, `413` over the size limit,
`415` unsupported container, `503` engine/model unavailable.

Engine discovery + per-session engine (both live on the server):

```
GET  /asr                  -> { engines: [{name, display_name, available, reason, is_default}],
                               default, engine_override, max_bytes, default_language }
PUT  /session/:id/asr      { "asr_engine": "baidu" | null }   -> 204 / 400 / 404
                             (null / "" clears -> server asr.engine 默认)
GET  /sessions, GET /sessions/:id 也带回 "asr_engine"
```

Nova side: `AsrCapabilities` (GET /asr snapshot) + `AsrEngine` (one entry),
`Session.asrEngine` (persisted by `SessionManager`), `SessionSettingsApi`
(`GET/PUT /session/:id/asr`), `SessionSettingsActivity` 的 `spinner_asr_engine`
（下标 0 恒为 "" = 跟随服务端默认），`ChatVoiceHelper#resolveSessionAsrEngine()`
每次上传时现读。

Rules to keep when touching this code path:

- **`engine_override` 是能力标志，不是猜测依据。** 选择器整节
  （`ll_asr_engine_section`）只在 `GET /asr` 回 `engine_override: true` 时 VISIBLE；
  端点 404（旧版服务端）或 `engine_override: false` 一律保持 GONE —— 服务端会
  忽略 `?engine=`，显示选择器只会给用户假的控制力。
- **`/asr` 只暴露引擎，不暴露 `asr.model`。** `whisper_cpp` 的 model 是文件路径，
  开放给请求方等于任意文件读。不要给 `?model=` 开口子。
- **"没有会话设置 = 不带 `?engine=`"。** `ChatVoiceHelper#resolveSessionAsrEngine()`
  返回 null 时不拼该参数，由服务端 `asr.engine` 决定；绝不在客户端兜底一个默认
  引擎名（那样会在服务端换默认引擎后继续用旧值）。
- **会话引擎失效（400 unknown engine）只重试一次，用服务端默认。**
  `finishRemoteRecording -> sendRemoteAsr(wav, engine, seq, allowFallback=true)`；
  400 时 `allowFallback && engine != null` 复用同一段 WAV、把 engine 置 null 重发，
  `remoteUploading` 保持 true（仍在 listening，不重新录音），并 toast
  `voice_asr_engine_fallback`。第二次失败（含 503）走原有提示路径。
- **403/404/503 的语义不变**：404 仍是「旧版服务端没有 /asr」→ 记 memo + 静默回退
  本地；503 仍是「服务端没有可用引擎」→ 原样弹服务端 error 文本。400 不再一律当
  普通错误——先按上面那条重试，第二次仍 400 才提示。
- **`spinner_asr_engine` 的数据是引擎名，不是展示名。** 用
  `ProviderLabelAdapter`（resolver 里把 `""` 映射到 `R.string.asr_engine_default`，
  把不可用引擎加 `asr_engine_unavailable_suffix`）。**不要**把它换成
  `ArrayAdapter<String>` 的数据列表，否则 `PUT /session/:id/asr` 会收到展示名。
  注意 `ProviderLabelAdapter#applyLabel` 对 null 才跳过、对 `""` 必须交给
  resolver，否则「跟随服务端默认」那一行是空白。
- **服务端回传的 `asrEngine` 不在引擎清单里时（引擎被卸载），保留它并追加到
  选择器末尾**，不静默改成"默认"：否则用户一保存就把服务端设置覆盖成默认。
- **`PUT /session/:id/asr` 没有 409。** ASR 引擎只影响客户端上传音频时的选择，
  不改正在进行的生成请求，会话生成中也能改（与 reasoning effort 不同）。
- `SessionSettingsActivity` 保存流程沿用同一套 `pendingCalls` 计数器：
  `asrEngineChanged` 计入 `apiCallsNeeded`，`setSessionAsrEngine` 成功/404 都
  `pendingCalls[0]--` 并在归零时 `completeSave(...)`；结果通过
  `RESULT_ASR_ENGINE` 回传（`ChatActivity#updateSessionInfoFromResult` 的
  `asrEngine` 参数：null = 未修改，"" = 清除）。
- `SettingsActivity` 的 `spinner_voice_mode` 是**客户端偏好**（是否走服务端识别），
  ASR 引擎是**服务端会话属性**——两者独立。不要把引擎选择搬到全局设置页，
  也不要往 `SessionSettingsActivity` 里加"识别方式"。

- **404 is not an error.** It means "this server predates `/asr`": record the
  `baseUrl` in `ChatVoiceHelper#UNSUPPORTED_ASR_SERVERS` (process-wide, in-memory)
  and fall back to local recognition for that attempt and every later one, so the
  user does not re-upload audio to a server that will never accept it. `503` is
  the opposite case - the server is alive but has no engine, so show its `error`
  text verbatim and do **not** silently downgrade.
- The 404 memo is silently honoured **only in `VOICE_AUTO`**. In `VOICE_SERVER`
  the fallback is suppressed (toast `voice_asr_unsupported_server` instead) and
  `canUseRemoteAsr(true)` deliberately ignores the memo, so a user who explicitly
  asked for the server still gets one attempt and the explanatory toast rather
  than a silent switch to local. `VOICE_LOCAL` never reads the memo at all - it
  must not touch the microphone, upload audio, or consult `apiClient`.
- `startVoiceInput()` reads `getVoiceInputMode()` fresh on every call; do not
  cache the mode in a field, and do not require a page rebuild after changing the
  spinner in `SettingsActivity` (the mode writes through immediately, unlike the
  provider/model pickers which save on the toolbar button).
- The voice-mode preference belongs to `SettingsActivity` (account-independent
  client behaviour). Do not move it into `SessionSettingsActivity` (that is
  per-session, and the mode applies to every session) or into an account editor
  (the mode is not a credential or per-server fact).
- `AsrCallback` carries the HTTP status code (`AsrApi.NETWORK_ERROR` for network
  failures) precisely so the two codes above stay distinguishable. Do not fold
  every non-200 into a text-only error like the other `api/` modules do.
- An empty capture never hits the network: `stop()` returns a 44-byte header-only
  WAV (`ChatVoiceRecorder#WAV_HEADER_SIZE`) and the helper shows
  `R.string.voice_asr_no_speech` instead of uploading.
- The recording cap (`ChatVoiceRecorder#MAX_DURATION_MS`, 60 s) only notifies
  `onRecordingCapReached()` from the capture thread; the helper hops to the UI
  thread and calls `finishRemoteRecording()`. Do not stop the recorder from the
  capture thread itself.
- Recording **and** waiting for the reply both count as `isListening()`, so
  `ChatActivity#setButtonStateSending/Normal` keep the LISTENING button while a
  recognition is in flight. Tapping the button again during that wait is a no-op
  (one recording must not be uploaded twice).
- `onPause` calls `cancelRemoteListening()`: leaving the page must release the
  microphone and must not let a late reply rewrite the input box. Every remote
  callback compares `remoteSeq` (bumped by cancel / new start) and returns early
  when stale.
- Recognized text goes through `VoiceTextNormalizer.normalizeFinal()` and then
  `join()` against the existing draft (same path as Vosk), so CJK spacing and the
  trailing `。` stay identical whichever engine produced the text.
- `AudioRecord` lifecycle: `stop()` joins the reader thread **before**
  `releaseRecord()`, and the read loop holds the record in a local variable - the
  field is nulled by the UI thread.

### Offline Voice Model (on-demand download)

The Vosk model is **no longer bundled in the APK**. A 42 MB zip in assets used to
fatten every install even though most users never touch local recognition (the
default `VOICE_AUTO` tries `POST /asr` first). The model is now downloaded on
first real use, into the same directory the assets-copy era used:

```
/sdcard/Android/data/net.wsdjeg.nova/files/vosk-model/     (VoskModelStore#getModelDir)
```

```
VoskModelStore        MODEL_ID / MODEL_VERSION / MODEL_URL / MODEL_ZIP_BYTES / MODEL_SHA256
                      isReady(context)   == 必需文件齐全 && (marker 缺失 || 版本一致)
                      getModelDir / getTmpDir / getPartFile
                      getDiskUsage / delete / sha256Hex / formatSize
VoskModelDownloader   download(context, listener)   进程级单飞 + 监听器列表
                      cancel() / resetState() / isRunning() / getCurrentState()
                      getDownloadedBytes() / getLastError()
                      addListener / removeListener  (页面 onStart / onStop)
VoskSpeechRecognizer  initModel() -> VoskModelStore.isReady?
                                       yes -> new Model(path) -> onModelReady()
                                       no  -> listener.onModelMissing()
ChatVoiceHelper       onModelMissing -> promptModelDownload()（确认框）
SettingsActivity      card_voice_input 里的「离线语音模型」一行 + 进度条
```

Rules to keep when touching this code path:

- **The assets copy path is gone on purpose.** `copyModelFromAssets` /
  `copyAssetDir` / `copyAssetFile` and the CI step that unpacked the zip into
  `app/src/main/assets/vosk-model-small-cn/` were deleted together. Do not
  "restore" them - a model in assets defeats the whole point (APK size).
- `VoskModelStore#isReady` is the **only** readiness check. Do not test
  `new File(dir).exists()` or `dir.list().length > 0`: a half-extracted or
  half-copied directory looks non-empty but Vosk cannot load it. The required
  file list (`am/final.mdl`, `conf/mfcc.conf`, `conf/model.conf`,
  `graph/HCLr.fst`, `graph/Gr.fst`) is the truth.
- A **missing marker is not a failure**: directories produced by the old
  assets-copy build have no `.nova-model` file and must keep working without a
  re-download. Only a marker whose version differs from
  `VoskModelStore.MODEL_VERSION` forces a re-install.
- `onModelMissing()` is a **separate callback** from `onModelError()`.
  "Not installed yet" is not an error; the helper answers it with a download
  confirmation dialog, never with an error toast. Do not fold it back into
  `onModelError`.
- **Nothing downloads silently.** Both entry points require an explicit tap:
  the confirm dialog in `ChatVoiceHelper#promptModelDownload`, and the button in
  `SettingsActivity`. Never auto-start a 42 MB download in the background.
- Cancelling the dialog must **not** dead-end the user: it falls through to
  `startSystemVoiceInput()` (`RecognizerIntent`), the same fallback as before.
  Download success reloads the model and auto-starts listening
  (`pendingListenOnReady`) so the user does not tap the mic twice.
- The zip is verified **by length and SHA-256** (`MODEL_ZIP_BYTES` /
  `MODEL_SHA256`, both pinned in `VoskModelStore`) before extraction. Do not
  relax this to "trust the server" or a HEAD check - a truncated zip unpacks into
  a directory that Vosk rejects at load time.
- `.part` resume uses a `Range` header: `206` appends, `200` restarts from
  scratch, `416` deletes the part and the next attempt re-downloads whole. The
  downloaded byte count is taken from bytes actually written, not from
  `Content-Length`.
- Extraction is **zip-slip guarded**: the zip's top-level directory is stripped,
  each entry's canonical path must stay under the temp dir, and entry count
  (`512`) plus total uncompressed bytes (`256 MB`) are capped. Keep all three -
  the archive comes from the public internet.
- Installation is **atomic**: extract into `vosk-model.tmp/`, then delete the old
  dir and `renameTo` the model dir, then write the marker. A failure at any step
  leaves the old model untouched and the state at `STATE_FAILED` (retryable).
- The downloader never touches `ApiClient`: the model URL is a public static
  asset unrelated to any account, `X-API-Key`, or server address, and the URL
  comes only from `VoskModelStore#MODEL_URL` (no runtime-supplied URL).
- `VoskModelDownloader` is **process-wide static**: one download at a time
  (`RUNNING`), and listeners are a list, so `SettingsActivity` and
  `ChatVoiceHelper` can observe the same download. Pages must
  `addListener` in `onStart` / `removeListener` in `onStop`; the download itself
  keeps running after the page goes away.
- `VoskModelDownloader#getCurrentState()` is a **progress snapshot only**.
  "Is the model usable" is always answered by `VoskModelStore#isReady` - a
  `STATE_READY` left over from an earlier session must not make a deleted model
  look installed. `resetState()` runs after `VoskModelStore#delete`.
- `SettingsActivity` renders that row from both sources: `isRunning()` ->
  progress text + bar; `STATE_FAILED` -> retry button; otherwise
  `VoskModelStore.isReady` decides between "Download" and "Delete".
- Deleting the model requires a confirmation dialog, and afterwards the next
  local recognition must need a fresh download - do not keep a loaded
  `org.vosk.Model` alive after a delete.
- Do not delete `values/strings_asr.xml`'s `offline_model_*` keys: both the
  settings row and the chat-side confirm dialog read them, and the app is
  bilingual (`values/` + `values-en/`).

---

## Development Rules

### File Modification

**Must use `action="overwrite"` to rewrite the entire file.**

Forbidden operations: replace, insert, delete (cause line number misalignment and code corruption).

### AGENTS.md Reload Rule (Strictly Enforced)

**After ANY modification to AGENTS.md, you MUST immediately execute `@set_prompt ./AGENTS.md` to reload it as the current session's system prompt.**

- Merely updating the file is NOT enough — rule changes take effect in the current session only after `set_prompt` is run.
- The complete workflow for AGENTS.md changes:

```
1. Modify AGENTS.md (action="overwrite")
2. Verify via @read_file
3. @set_prompt ./AGENTS.md          <- make rules effective NOW
4. @git_add / @git_commit / @git_push
```

> **Lesson learned**: The "Java Source File Organization Rule" was written into AGENTS.md (commit `8bccc5d`), but `set_prompt` was not executed, so the new rule did not take effect in the current session until the user pointed it out. Always reload after updating.

### Java Source File Organization Rule (Strictly Enforced)

**Each public top-level class/interface MUST live in its own `.java` file, and the file name MUST match the class name exactly.**

- One `.java` file contains at most ONE public top-level class.
- When promoting a package-private class to `public`, you MUST split it into a separate file **in the same commit**.
- Project convention: **one class per file** (see `Message.java`, `Session.java`, `Account.java`, `ToolCall.java`, `ToolCallFunction.java`, `ToolCallState.java`, `ProviderQuota.java`, `QuotaMeter.java`).
- Before creating or modifying a class declaration, verify that file name, class name, and visibility all match.

Violating this rule causes `javac` errors like:

```
error: class Foo is public, should be declared in a file named Foo.java
```

> **Lesson learned**: `ToolCallFunction` and `ToolCallState` were once package-private classes inside `ToolCall.java`. Promoting them to `public` without splitting into separate files broke the CI build (fixed in commit `721cf59`). Changing a class's visibility is never a one-line change in Java — always check the file layout.

### CHANGELOG.md Protection Rule (Strictly Enforced)

**CHANGELOG.md may only be modified during an official release!**

- Do NOT create, modify, or update CHANGELOG.md during development.
- Do NOT touch CHANGELOG.md in feat/fix/refactor/docs or any daily commits.
- CHANGELOG.md may only be modified when executing the "Official Release Steps".
- During a release, use `git log` to compile commit history and write entries by category.

Violating this rule leads to:
1. CHANGELOG content out of sync with actual releases.
2. Redundant rework during release preparation.
3. Development-phase entries polluting the official release record.

### Mandatory Workflow: Verify -> Add -> Commit -> Push

**After every file modification, the following workflow must be executed automatically without waiting for user confirmation.**

```
Modify File -> Verify -> git add -> git commit -> git push
```

#### Correct Flow

```
1. Modify file (using @write_file or other tools)
2. Verify modification (use @read_file to confirm correctness)
3. @git_add path="modified_file" - wait for result
4. @git_commit message="feat: description" - wait for result
5. @git_push - wait for result
6. Done! Inform the user that changes have been pushed.
```

#### Forbidden Behaviors

- Modifying a file without committing or pushing, waiting for the user to ask.
- Committing without pushing.
- Skipping the verification step before committing.
- Sending multiple git commands in a single batch.
- Modifying CHANGELOG.md during development.

#### Checklist

After each modification, confirm:

- [ ] **Verify**: Use @read_file to confirm the change is correct.
- [ ] **Add**: @git_add to stage the file.
- [ ] **Commit**: @git_commit with conventional commit format.
- [ ] **Push**: @git_push to push to remote.

### Commit Message Format

```
feat: new feature
fix: bug fix
refactor: code refactoring
docs: documentation update
chore: build/tooling
```

### Code Modification Principle

Before modifying any class/function/variable, always use `@read_file` or `@search_text` to inspect the source code and confirm its existence.

Never call methods from memory or guess.

### API Documentation

Fetch the latest API documentation online each time:

```
@fetch_web url="https://raw.githubusercontent.com/wsdjeg/chat.nvim/refs/heads/master/docs/api/http.md"
```

Do NOT download the documentation to local storage. Always fetch online to ensure the latest version.

---

## Version Management & Release Process

### Version Numbers

Version numbers are maintained in `app/build.gradle`:

| Property | Description | Example |
|----------|-------------|---------|
| `versionCode` | Integer, incremented each release | `3` |
| `versionName` | Semantic version, `-dev` suffix during development | `"3.0-dev"` / `"3.0.0"` |

### Version Lifecycle

```
Development Phase                        Release Phase
┌────────────────────────┐              ┌────────────────────────┐
│ versionName has -dev   │              │ Remove -dev suffix     │
│ suffix                 │  ─────────>  │ Compile CHANGELOG      │
│ e.g. "3.0-dev"         │              │ Update README          │
│                        │              │ Commit chore: release   │
└────────────────────────┘              └────────────────────────┘
```

### CI/CD Auto-Release (`.github/workflows/release.yml`)

Three trigger scenarios:

| Trigger | Action |
|---------|--------|
| **Pull Request** | Build validation only, no release. |
| **Push to master** (non-release commit) | Auto-create/update prerelease. APK plus the desktop zips, all named `Nova-v{version}…`. |
| **Push to master** (commit message contains `chore: release`) | Auto-create official Release + tag. APK named `Nova-v{version}.apk`. CHANGELOG attached. |

> **Note**: No manual tag creation or push is needed. CI creates tags automatically via `gh release create --target`.
> Tags created with `GITHUB_TOKEN` do not trigger a new workflow run, avoiding duplicate builds.

**`build-desktop` builds three platforms now (`macos-15` / arm64 was dropped).**
The `macos-15` runner sat in the queue for many minutes every run
(`Waiting for a runner to pick up this job...`) and held up both `prerelease` and
`release`. The matrix is ubuntu-latest / windows-latest / macos-15-intel only,
and the produced assets are linux-x64 / win-x64 / mac-x64 - Apple Silicon users
run the Intel bundle through Rosetta. If you ever re-add the arm64 runner, the
matrix entry, the `platformTags` comment in `desktop/build.gradle`, the release /
prerelease notes tables, the `gh release create` file lists and README all have
to be updated together.

### CI Signing Rule (Strictly Enforced)

**Do NOT use GitHub Secret to store the debug keystore!**

- The debug keystore must be cached using `actions/cache` with key `android-debug-keystore-v2` (the key is `v2` since the cached path list gained `~/.android/debug.keystore`).
- Do NOT base64-encode the keystore into a GitHub Secret (e.g. `DEBUG_KEYSTORE_BASE64`).
- Do NOT reference any keystore-related Secret in the workflow.
- When cache miss occurs, generate a new keystore using `keytool`.

`actions/cache` entries are evicted after **7 days without access**, and an evicted
keystore means the next build signs with a freshly generated certificate - the
installed app then refuses the update (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
`.github/workflows/keep-keystore.yml` therefore runs daily (`schedule` +
`workflow_dispatch`) and does nothing but restore the same cache key, which
refreshes its accessed time:

- The `key` / `path` block and the `keytool` command line are a **copy** of
  `release.yml`'s - change one and you must change the other, otherwise the job
  "touches" a different cache entry and the real one still expires.
- It deliberately does not reuse `release.yml`: that would drag the Android build
  plus the four-platform desktop packaging into a daily run.
- The job must keep its cache-miss `keytool` step: `actions/cache` only uploads
  on a miss, so without it a lost entry would never be recreated.
- GitHub disables `schedule` triggers after 60 days of repository inactivity;
  re-enable the workflow in the Actions tab if it stops running.

Rationale: GitHub Secrets have size limits, are complex to manage, and Secret rotation causes signing inconsistency. The cache approach is simpler, more reliable, and sufficient for debug signing consistency.

### Official Release Steps

Example: releasing v3.0:

```
1. Update app/build.gradle
   versionName "3.0-dev" -> "3.0.0"
   (versionCode: keep current or +1)

2. Update CHANGELOG.md
   Add a ## [v3.0.0] section
   Categorize all commits since the last release:
     ### feat (New Features)
     ### fix (Bug Fixes)
     ### style (Style Adjustments)
     ### refactor (Code Refactoring)
     ### docs (Documentation Updates)
     ### chore (Build/Tooling)
   Format: - {commit_hash} {commit_message}

3. Update README.md
   Add new feature descriptions
   Update project structure section

4. Commit and push (CI auto-creates tag + Release)
   git add app/build.gradle CHANGELOG.md README.md
   git commit -m "chore: release v3.0.0"
   git push

   No manual tag creation or push needed!
   CI detects the "chore: release" commit and automatically:
   - Builds the APK
   - Creates the v3.0.0 tag (via gh release create --target)
   - Creates an official GitHub Release with CHANGELOG attached
```

### Development Phase Version Bump

When starting a new development cycle:

```
1. Update app/build.gradle
   versionCode +1
   versionName "X.0.0" -> "X+1.0-dev"

2. Commit and push
   git add app/build.gradle
   git commit -m "chore: bump version to X+1.0-dev"
   git push
```

### Tag Naming Convention

- Official release: `v1.0`, `v2.0`, `v3.0` (no patch number)
- Prerelease: `prerelease` (fixed name, auto-updated on each push to master)
- All tags are created automatically by CI; no manual operation required.

---

## Resource Files

`res/layout/` (41 files)
- activity_chat.xml, activity_session_list.xml, activity_session_settings.xml
- activity_settings.xml, activity_account_manager.xml, activity_account_edit.xml
- activity_about.xml, activity_weixin_login.xml, activity_lark_login.xml
- activity_log_viewer.xml, activity_server_log.xml, activity_usage_stats.xml, activity_trash.xml
- item_message.xml, item_message_bot.xml, item_message_user.xml, item_message_error.xml
- item_message_notice.xml, item_reasoning.xml, item_round_usage.xml
- item_session.xml, item_account.xml, item_tool_call.xml, item_tool_result.xml
- item_bridge.xml, item_time_separator.xml, item_about_link.xml
- item_skill.xml, item_skill_status.xml, item_log_entry.xml, item_server_log.xml
- item_trash.xml, item_usage_record.xml
- item_quota_meter.xml, item_quota_balance.xml, item_selector_spinner.xml (40dp, 全应用统一), item_selector_dropdown.xml
- dialog_account.xml, dialog_download_progress.xml, dialog_update_info.xml
- dialog_voice_input.xml

`res/menu/` (11 files)
- chat_menu.xml, main_menu.xml, session_list_menu.xml, trash_menu.xml
- session_settings_menu.xml, account_manager_menu.xml, account_edit_menu.xml
- settings_menu.xml, log_viewer_menu.xml, server_log_menu.xml
- usage_stats_menu.xml

`res/drawable/` (98 files)
- Bubble / card backgrounds: ai_message_bg.xml, user_message_bg.xml, error_message_bg.xml
- tool_call_bg.xml, tool_result_bg.xml, reasoning_bg.xml, notice_message_bg.xml
- about_card_bg.xml, about_icon_bg.xml, trash_snapshot_bg.xml
- Image ref chips: image_ref_user_bg.xml (user bubble), image_ref_bot_bg.xml (AI bubble)
- Input / buttons: input_bg.xml, send_button_bg.xml, btn_stop_bg.xml
- listening_button_bg.xml, mic_button_bg.xml
- Tags / chips: account_tag_bg.xml, provider_tag_bg.xml, builtin_tag_bg.xml
- session_count_bg.xml, session_icon_bg.xml, color_selector_bg.xml
- skills_popup_bg.xml
- Quota card: quota_meter_progress.xml, quota_hint_bg.xml, ai_selector_bg.xml
- ai_status_badge_bg.xml, cache_hit_badge_bg.xml, token_usage_progress.xml
- Icons: ic_launcher*.xml, ic_about_*.xml, ic_add.xml, ic_arrow_back.xml
- ic_arrow_down.xml, ic_chevron_down.xml, ic_chevron_up.xml, ic_close.xml
- ic_more_vert_white.xml, ic_mic.xml, ic_voice_wave.xml, ic_send.xml, ic_stop.xml
- ic_search_white.xml, ic_save_white.xml, ic_pin.xml, ic_copy.xml, ic_info.xml
- ic_account_star.xml, ic_account_star_border.xml, ic_account_edit.xml, ic_account_delete.xml
- ic_ai_robot.xml, ic_card_bridge.xml, ic_card_filter.xml, ic_card_session.xml
- ic_card_usage.xml, ic_card_records.xml
- ic_quota_clock.xml, ic_quota_calendar.xml, ic_quota_wallet.xml,
- ic_quota_refresh.xml, ic_quota_updated.xml
- ic_selector_arrow.xml
- ic_trash_restore.xml, ic_trash_delete.xml
- Other values: colors.xml, dimens.xml, themes.xml (values/ + values-night/)
- Strings: strings.xml, strings_about.xml, strings_account.xml, strings_asr.xml,
  strings_chat.xml, strings_lark.xml, strings_trash.xml (+ values-en/ mirrors) -
  per-page strings live in their own file (`strings_account.xml` holds
  `delete_account_confirm_message`), never in the big `strings.xml`

---

## Desktop Module (`:desktop`)

The desktop client is a second UI on top of the same `:core` layer: it reuses
`AccountStore` / `SessionStore` / `SettingsStore` / `ApiClient` /
`ChatStreamHelper` / `ImageCacheStore` / `WavEncoder` / `CodeTokenizer`, so both
ends speak to chat.nvim identically and only the presentation differs.
**Business rules live in `:core`; never fork them into `desktop/`.**

```
desktop/src/main/java/net/wsdjeg/nova/desktop/
├── Launcher.java                 # main() - does NOT extend Application (JavaFX on classpath)
├── DesktopApp.java               # main window, windows/stages, session list, auto refresh
├── JavaFxPlatform.java           # core Platform seam: post -> Platform.runLater, timers, stderr log
├── PropertiesStore.java          # KeyValueStore on a .properties file (async flush)
├── DesktopStores.java            # the three stores (accounts / sessions / settings)
├── DesktopAccountManager.java    # AccountStore + "delete account's sessions" hook
├── ChatPane.java                 # chat: SSE tail, visible items, images, actions, skills, voice
├── ChatMessageMapper.java        # ChatMessage -> Message (same rules as Android)
├── MarkdownRenderer.java         # Markdown -> JavaFX nodes (bubbles + reasoning, no Markwon)
├── SessionListCell.java          # session row (pin mark, account tag, provider display name, usage)
├── SessionActions.java           # rename / pin / delete
├── SessionSettingsPane.java      # session settings window (+ quota card, bridge, ASR engine)
├── QuotaCard.java                # meters + balance rendering
├── ProviderCache.java            # GET /providers + display-name cache refresh
├── DesktopImageLoader.java       # bubble thumbnails (FileApi + ImageCacheStore + LRU)
├── DesktopUploadHelper.java      # FileChooser -> POST /session/:id/upload -> path
├── DesktopVoiceRecorder.java     # Java Sound TargetDataLine -> WAV
├── DesktopVoiceHelper.java       # POST /asr (+ 404 memo / 400 retry / 503 surface)
├── SkillCompleter.java           # slash-command popup (GET /skills, 5 min cache)
├── TrashPane.java                # session trash (cross-account, restore / purge)
├── UsageStatsPane.java           # usage stats (window + provider/model filters)
├── ServerLogPane.java            # server runtime logs (/logs cursor polling)
├── AppSettingsPane.java          # theme / language / voice mode / tag color / default provider·model
├── AboutPane.java                # version, repo link, manual update check
├── NovaVersion.java              # VERSION (mirrors app/build.gradle versionName) + repo URLs
├── WeChatLoginPane.java          # WeChat QR login (per account)
├── LarkLoginPane.java            # Lark user authorization (authorize_url + code)
├── DesktopQrCode.java            # ZXing -> JavaFX image
├── NovaLogo.java                 # Nova "N" logo drawn with Java2D (window icons + about page)
├── NovaLogoWriter.java           # build-time writer: png / ico / icns for jpackage --icon
├── NovaIcons.java                # SVG path icons (JavaFX has no colour emoji font - never use emoji glyphs)
├── AccountManagerPane.java       # account list (color bar, probe badges, import / export)
└── AccountEditorPane.java        # account form (+ per-account WeChat / Lark entries)
```

### Desktop UI conventions

- **Threading.** Every JavaFX node is created on the FX thread; `DesktopApp`
  builds controls inside `start()`, never in field initializers. Callbacks from
  `:core` already land on the FX thread via `JavaFxPlatform`.
- **Windows.** Secondary screens are single-instance `Stage`s owned by the main
  window (`openTrash` / `openUsageStats` / `openServerLogs` / `openAppSettings` /
  `openAbout`): repeated clicks only `toFront()`. Anything that starts a timer
  must stop it on close - `ServerLogPane#stop`, `WeChatLoginPane#stop`,
  `LarkLoginPane#stop`.
- **JavaFX version (IME candidate window).** `desktop/build.gradle` pins
  `javafxVersion = '22.0.2'`. **Do not downgrade back to 21.0.x.** The IME
  candidate window position depends on `GlassViewEventHandler#getInputMethodCandidatePos`
  scaling the candidate coordinates to platform pixels
  (`screen.toPlatformX/Y`) - that is JDK-8189282 + JDK-8254126 (one commit,
  `5b1fce55`), and it only shipped in **JavaFX 22+**. `jfx21u` never got the
  backport, so on 21.0.x a Chinese IME (Microsoft Pinyin) puts its candidate box
  away from the caret on a Hi-DPI screen (Windows 125% / 150%, the common case).
  This is a toolkit bug, not something `ChatPane` can fix: `TextInputControlSkin#getTextLocation`
  returns logical coordinates and the glass layer is what had to scale them, so
  no client-side `getInputMethodRequests` override can repair it.
- **Input method state is never touched by app code.** `ChatPane` only reads
  `input.getText()`; it does not install a `TextFormatter`, does not call
  `setText` on every keystroke, and does not consume `KEY_PRESSED` except for
  Ctrl+Enter. Anything that rewrites the input text while composing (a
  formatter, a slash-normalisation rewrite, a `positionCaret` call inside the
  text listener) breaks the IME composition and makes the candidate box jump.
  The slash-variant normalisation lives in `SkillCompleter` (match-only) for
  exactly that reason - keep it read-only.
- **Visible items.** `ChatPane` mirrors Android's `MessageAdapter#visibleItems`:
  `TimeSeparatorItem` / `ReasoningItem` / `ToolCallItem` / `RoundUsageItem` /
  `Message`, with the same 5-minute separator gap and the same stable keys.
  Fold state lives in `ChatPane` fields keyed by stable key, so an SSE refresh
  never loses an expansion. Those keys are **scoped by session id**
  (`ChatPane#collapseKey`): reasoning / tool-call stable keys contain the
  server index, which restarts at 1 per session, so an unscoped key leaks an
  expansion from one session into the same index of another. Render keys are
  scoped the same way (`sessionId + "|" + itemKey`), so a node cached for one
  session can never be reused for another (its callbacks close over the old
  session's messages - a reused node would delete / copy the wrong message).
- **Rendering reuses nodes.** `renderMessages()` runs every 80 ms while a reply
  streams, so it never clears and rebuilds the whole tree: each visible item has
  a stable key + content signature (`itemSignature` / `messageSignature`), and
  an item whose signature is unchanged hands back its previous `Node`. The
  signature must cover **every field the builder reads** - missing
  `hasToolCalls` / `hasImages` (or the still-thinking flag for a reasoning card)
  makes a stale node survive a change. Never reuse a node whose key appears
  twice in the same frame (`usedKeys` guard: JavaFX throws on duplicate
  children); `sameNodes()` then skips `setAll` entirely when nothing changed.
- **History paging.** `ChatPane` never calls `getMessages()` (full history).
  Opening a session reads `GET /session/:id` for `message_count`, then fetches
  only the last page (`since = max(1, message_count - PAGE_SIZE + 1)`,
  `PAGE_SIZE = 50`, same as Android). The session list's `Session` already
  carries `message_count`, so the page request is issued **in parallel** with
  the detail request (`loadInitialPage`) and the detail response only validates
  the count (a mismatch - the session grew meanwhile - refetches); a `replace`
  request that a newer replace request overtook is dropped via
  `messagesRequestSeq`. Scrolling to the top appends one older
  page (`loadOlderMessages`, throttled by `MIN_LOAD_INTERVAL_MS = 300`), SSE
  `done` / retry only fetch the delta
  (`since = processedServerMessageCount + 1`), and deleting a message reloads
  whole pages because the server indices shift. Dedup is by **server index**
  (`loadedServerIndices`), never by content; `on_complete` usage is attached by
  the server-index-adjacency rule (`attachRoundUsage`), and a pending user
  bubble is replaced in place when the same message comes back from history
  (`findPendingMessageIndex`). Scroll handling is programmatic-safe: every
  `setVvalue` goes through `applyVvalue` so the "user scrolled to top" listener
  cannot fire a paging request.
- **Session info block.** Collapsed by default: the title row carries the title
  plus one summary line (`model · 思考强度`), detail block holds
  provider·model → cwd → token usage in that fixed order. The summary line is
  hidden while expanded (row 2 of the detail block already renders the model,
  so leaving it visible would print the same value twice). Expanding is "tap
  the title row", collapsing is "tap anything else" (`MOUSE_PRESSED` filter,
  the event is never consumed). Nothing in the detail block triggers a
  request; `refreshSessionDetail()` runs only when history gained a message.
- **Images.** Same rule as Android: upload first, send the returned path in
  `images`, thumbnail from `GET /session/:id/file` with the file-name chip as
  placeholder / fallback. The attachment bar is its own row above the input
  row and is `GONE` when empty, and sending is refused while
  `DesktopUploadHelper#isUploading()`.
- **Voice.** `DesktopVoiceHelper` reads `getVoiceInputMode()` on every tap
  (never cached), treats 404 as "old server" (memo per `baseUrl`, ignored in
  `VOICE_SERVER`), surfaces 503 verbatim, and retries once with the server
  default on 400 unknown engine. Recording *and* waiting for the reply both
  count as "listening", so a second tap during the wait is a no-op.
- **Voice state machine (three states, one notification entry).**
  `DesktopVoiceHelper` exposes `STATE_IDLE` / `STATE_RECORDING` /
  `STATE_RECOGNIZING` and every transition goes through `setState(int)` ->
  `Callback#onVoiceStateChanged(int)`; `ChatPane#applyVoiceButtonState` is the
  only place that paints the button (`语音` / `停止录音` / `识别中…` + disabled
  while recognizing). The old single boolean was the bug: the success path set
  `uploading = false` and **never notified**, so the button stayed on
  「停止录音」 forever while the helper was actually idle — the next tap started
  a brand-new recording instead of finishing the old one, and the user saw
  "按了没反应 / 界面一直显示停止录音". Every terminal path (empty result, empty
  capture, recording error, 404, cancel) must go through `setState`, exactly
  like Android's `restoreButtonState`.
- **Voice capture format (don't ask for 16k/mono only).**
  `DesktopVoiceRecorder` tries a candidate list (16k mono first, then 48k /
  44.1k / 32k / 22.05k, then stereo) and opens each with `getLine()` +
  `open(format, bufferBytes)` — it must **not** pre-filter with
  `AudioSystem.isLineSupported` (it returns false in plenty of ALSA / exclusive
  mode setups where `open()` actually works). Windows shared-mode devices often
  only hand out 44.1k / 48k, so asking for 16k/mono alone read as
  "no microphone / no recording". `captureFormat` comes from
  `line.getFormat()` (the driver may change it), and `stop()` downmixes to mono
  by averaging channels and resamples linearly to 16k before
  `WavEncoder.toWav` — the server parses the WAV header, but Vosk / whisper
  need 16k. A failed `open()` must `closeQuietly(newLine)` (the field is not
  assigned yet), otherwise each attempt leaks a line and the device stays busy.
- **Input device selection (desktop only).** `AudioSystem.getLine()` grabs the
  first openable line on the **system default** mixer, which on Windows is often
  「立体声混音」or a virtual / camera device: the capture is non-empty (bytes grow
  normally) but nearly all zeros, so it passes the "non-empty" check and
  `/asr` answers 200 with `text: ""` — the user sees 「没有识别到内容，请再说一次」
  and re-speaks forever while the real cause is the wrong device.
  `SettingsStore#getVoiceInputDevice()` (empty string = system default) stores a
  **mixer name** (not an index — indices shift when a USB mic is plugged in) and
  is read fresh on every `startRecording()`, same write-through rule as
  `getVoiceInputMode()`. `DesktopVoiceRecorder#start(listener, deviceName)`
  resolves the name to a `Mixer.Info` and must use
  `AudioSystem.getMixer(info).getLine(DataLine.Info)` — `AudioSystem.getLine()`
  only ever touches the default mixer, which would make the picker a no-op.
  A saved name that is missing on this machine (other box / unplugged USB mic)
  logs and falls back to the system default instead of failing the recording.
  `listInputDevices()` filters by **line class** (`getTargetLineInfo()` provides
  a `TargetDataLine`), never by `isLineSupported(someFormat)` — same ALSA /
  exclusive-mode trap as the format probe above: "Port Mixer" entries have no
  capture line at all and must stay out of the dropdown.
- **Silence is measured, not guessed.** `stop()` computes peak / RMS percentages
  (full-scale, one O(n) pass over the 16k mono samples) and logs them together
  with the mixer name; `lastPeakPercent < SILENCE_PEAK_PERCENT` (2% ≈ -34 dBFS)
  additionally logs a warning. The audio is **still uploaded** — the server may
  recognise something from a very quiet clip — but `DesktopVoiceHelper` keeps
  `silentCapture` and answers an empty result with 「录到的音量过低，请检查
  麦克风或在设置里换个输入设备」 instead of 「没有识别到内容，请再说一次」.
  Never turn this into a client-side refusal, and never hardcode the threshold
  outside `DesktopVoiceRecorder.SILENCE_PEAK_PERCENT`: it is the only thing that
  tells "wrong device / muted mic" apart from "the model did not hear it".
- **Accounts.** Row structure follows Android's "Account Card Layout" (4 dp color
  bar, name + badge group, URL, last-used, plus the enable toggle). Deleting asks
  for confirmation first (`AccountManagerPane#delete` -> `Alert(CONFIRMATION)`)
  because the account's local sessions go with it - same rule as Android's
  "Delete Confirmation" section; its `删除账号「{0}」？该账号的本地会话也会一起删除。`
  is the translation of `delete_account_confirm_message`. Connection
  status is **not** persisted: `reload()` probes every account with
  `ApiClient#testConnection` and pushes `STATUS_*` into the cell.
  `AccountStore#getAccountColor` needs the global `SettingsStore` (passing `null`
  NPEs for accounts without a custom color).
- **Session list account tag.** The account name belongs to the **row**, not to
  the window: `SessionListCell` line 1 renders pin → account tag → title (the
  same constraint chain as Android's `item_session.xml`: `imagePin` →
  `textAccount` → `textSessionTitle`), because the list aggregates sessions of
  every account and a global "账号：PC" label cannot tell which row belongs to
  whom. `DesktopApp#buildToolBar` therefore carries action buttons only - do not
  add an account label back to the toolbar (nor to the status line). The tag
  color comes from `AccountStore#getAccountColor(account, settings)` (custom
  color > global setting) with the Android contrast algorithm
  (`SessionAdapter#getContrastColor`) picking black or white text. A session
  whose account cannot be resolved draws **no** tag (Android sets `textAccount`
  to `GONE`) - never a placeholder like "未配置账号". `listSignature` includes
  `session.getAccountId()` for the same reason: without it the 10 s auto refresh
  judges the list unchanged and skips `setAll` when a session moves accounts.
- **Per-account integrations.** WeChat / Lark entries live in
  `AccountEditorPane` and are hidden in "add account" mode (no saved server to
  log in against). Both build their `ApiClient` from the **form's** host + key,
  not from the active account.
- **Lark / WeChat state machines** are copied 1:1 from the Android screens:
  same status words, same badge/text/subtitle split, `is_fresh=false` drops the
  cached `authorize_url`, `202` on `/lark/login/code` only means "accepted"
  (resume polling), and `DELETE /lark/credentials` is described as clearing the
  **user** authorization (the bot token is unaffected).
- **Version.** `NovaVersion.VERSION` must be bumped together with
  `app/build.gradle#versionName` on release; the desktop module has no resource
  filtering on purpose.

### Desktop UI Strings (`DesktopStrings`)

The desktop module has no resource step (no AAPT, no `R` class), so there is no
`strings.xml` and no `values-en/` - they would never be compiled into the
artifact. The desktop "strings table" is `DesktopStrings`: one Java file,
**Chinese text as the key, English as the value**.

```
import static net.wsdjeg.nova.desktop.DesktopStrings.t;
new Button(t("发送"));
setStatus(t("已加载 {0} 个会话", sessions.size()));
```

Rules to keep when touching this code path:

- **The key is the Chinese source text.** `t()` returns its argument unchanged
  in Chinese mode (no lookup, no substitution); in English mode it looks up the
  `EN` map and falls back to the Chinese text when the entry is missing. A
  missing translation therefore never yields an empty string and never throws,
  so a new string may ship Chinese-only and get its translation later.
- **Dynamic values go through placeholders** (`{0}` / `{1}` ...):
  `t("共 {0} 个会话，已筛选 {1} 个", total, shown)`. Never concatenate the
  sentence outside the table - English word order differs from Chinese and only
  the whole sentence lets the translation decide the order. `t()` replaces
  `{n}` literally (no `String.format`), because the Chinese text contains `%`
  and 「」.
- **Translate only human-readable text.** Protocol values (`role`,
  `reasoning_effort`, ASR engine names, provider module names, language codes,
  the `?level=` filter values) are sent to the server and must never enter the
  table. Model names, engine display names and provider `display_name` come
  from the server and are not translated either.
- Language comes from `SettingsStore#getLanguage()` (the same key Android uses):
  `LANGUAGE_ENGLISH` / `LANGUAGE_CHINESE` / `LANGUAGE_SYSTEM` (follows the
  system Locale - anything not starting with `zh` counts as English).
  `DesktopApp#start` calls `DesktopStrings.applySettings(...)` once, before any
  control is built.
- Language is a **process-level** setting: changing it does not re-text already
  built controls (a JavaFX `Label`'s text is a creation-time snapshot), so the
  settings page says "takes effect after restart", same wording as the theme.
- **Label arrays are instance fields, not `static`.** A `static final String[]`
  built with `t(...)` can be initialized before `applySettings()` runs (first
  touch of the class), freezing the pre-setting language. Keep them as instance
  fields (`windowLabels`, `levelLabels`, `effortLabels`, `allLabel`,
  `modelsLoading`) so they cannot be computed earlier than the panel.
- Only the "all / default" entry of a protocol dropdown is translated
  (`t("全部")` in `levelLabels`, `t("默认")` in `effortLabels`); the remaining
  entries (`error`/`warn`/`info`/`debug`, `low`/`medium`/`high`) are request
  values. "Is this the all/default entry" is decided by comparing against the
  translated label field (`allLabel`, `modelsLoading`), never against a
  hardcoded Chinese literal.
- The table is grouped by screen (`// ── 页面（Class）──`); adding a translation
  touches this one file only. Migrating a screen moves its whole string set in
  one commit together with the `import static ...DesktopStrings.t;` line.

### Desktop Icons (`NovaIcons`)

**JavaFX has no colour emoji font**, so emoji / geometric glyphs (`🧠` `⚡` `🔧`
`✅` `❌` `📌` `★` `☆` `✎` `🗑` `▲` `▼` `↑` `↓` `×`) render as tofu boxes or in
monochrome and must never appear in desktop UI strings. Every icon is an
`SVGPath` wrapped by `NovaIcons`:

```java
NovaIcons.of(NovaIcons.BOLT, 11, "#999999")             // -> NovaIcons.Icon node
NovaIcons.button(NovaIcons.STAR, 16, "#2196F3", "设为当前账号")   // icon-only Button
NovaIcons.text("42%", 11, "#666666")                    // Text for a TextFlow
icon.setPath(NovaIcons.CHEVRON_UP)                      // swap the glyph in place
```

- Path data is copied from the matching Android vector drawable where one
  exists (`ic_pin`, `ic_account_star`, `ic_account_star_border`,
  `ic_account_edit`, `ic_account_delete`, `ic_arrow_up`, `ic_arrow_down`,
  `ic_close`) and from Material Design otherwise (`psychology`, `build`,
  `check_circle`, `cancel`, `bolt`, `arrow_upward`, `arrow_downward`). Change
  both ends together, same rule as `NovaLogo`.
- `NovaIcons.of` returns a fixed `size x size` `Pane` (not a `StackPane`: a
  `StackPane` re-centres on the unscaled `layoutBounds`) whose SVGPath is scaled
  so its **longest bbox edge** equals `size` and then translated to the centre.
  Icons are `mouseTransparent` so clicks reach the card / hint / button.
- Icons inside a `TextFlow` (`UsageStatsPane`, `SessionSettingsPane`) rely on
  `Icon#getBaselineOffset()` returning `size * 0.8`; the default
  `BASELINE_OFFSET_SAME_AS_HEIGHT` drops them below the baseline.
  **There is no `setBaselineOffset(double)` on `Node` / `Region` / `Pane`** -
  `getBaselineOffset()` is declared on `Parent` and is the only extension point,
  so `NovaIcons.Icon` (a `Pane` subclass) overrides it. Do not try to "fix" it by
  calling a setter.
- An icon that changes shape must be an `Icon` mutation (`setPath`), never a
  rebuilt node: the fold toggle in `ChatPane` closes over the node it first
  created.
- `FoldHint` (`ChatPane`) is the shared `展开` / `收起` widget (text + chevron
  icon); it `consume()`s its click so the enclosing card header cannot toggle
  a second time.
- **Fold toggles are bound to `MOUSE_PRESSED`, never `MOUSE_CLICKED`.** While a
  reply streams, `ChatStreamHelper` republishes every 80 ms and the item
  signature (which hashes the reasoning text / tool arguments) changes with it,
  so `renderMessages()` rebuilds the whole card - new `VBox`, new `header`, new
  `FoldHint` instances. JavaFX does not deliver `MOUSE_CLICKED` to the node
  that was pressed: `Scene.ClickGenerator.postProcess` walks the pressed and
  released target chains and fires the event on their **common ancestor**. When
  the two chains point at different node instances (the card was rebuilt, or
  the streaming tail grew and shifted the pointer onto the body), the common
  ancestor degrades to `messagesBox` and the card's handler never runs - the
  symptom is exactly "思考中… 的卡片点不开". `MOUSE_PRESSED` is a single event
  dispatched to the node hit at that instant, so it is immune to both the
  rebuild and the layout drift. Do not "simplify" it back to
  `setOnMouseClicked` - same rule on the reasoning card, the tool call card and
  the tool result card.
- Strings in `DesktopStrings` carry **no** icon glyphs: the ⚡ of a cache-hit
  fragment is `NovaIcons.BOLT` inserted next to `t("缓存命中 {0}%")`.

### Desktop Message Rendering (`ChatPane` mirrors `MessageAdapter`)

Desktop message rendering is a **1:1 transcription of Android's `MessageAdapter`**,
not an independent design. Each visible item kind has one builder whose colors /
sizes / fonts / fold rules are copied from the matching `item_*.xml` + `colors.xml`
entry:

| Visible item | Builder | Android counterpart |
|---|---|---|
| `TimeSeparatorItem` | `buildTimeSeparator` | `item_time_separator` (11sp / `time_text` `#999999`) |
| `ReasoningItem` | `buildReasoningCard` | `item_reasoning` + `bindReasoningViewHolder` |
| `ToolCallItem` | `buildToolCallCard` | `item_tool_call` + `bindToolCallViewHolder` |
| `Message` (role=tool) | `buildToolResultCard` | `item_tool_result` + `bindToolResultViewHolder` |
| `Message` (user / bot) | `buildBubble` | `item_message_user` / `item_message_bot` |
| `Message` (error / notice) | `buildSystemBubble` | `item_message_error` / `item_message_notice` |
| `RoundUsageItem` | `buildUsageBadge` | `item_round_usage` |

Rules to keep when touching this code path:

- **Tool results (`role=tool`) never go through `MarkdownRenderer`.** They are
  JSON / logs / diffs: the card renders them as **monospace plain text** with
  `#CCCCCC` (`code_block_bg`) background and a 1-line fold. Running them through
  the Markdown path (the pre-fix behaviour) ate `*` `_` `#` `` ` `` as markup.
  Same for tool **arguments** (`ToolCallItem`), which get `prettyJson` first
  (Android `formatJson`), falling back to the raw string on parse failure.
- **Both fold sets exist**: `expandedToolCalls` (arguments) and
  `expandedToolResults` (role=tool messages), keyed like Android's stable keys.
  The tool-result fold state must be part of `messageSignature()`, otherwise
  clicking 展开 hands back the cached collapsed node.
- Tool card fold geometry matches Android `applyFoldState`: `> 1` wrapped line
  makes it foldable, collapsed = first visual line only, expanded and
  `<= 10` lines = auto height, expanded and `> 10` lines = fixed
  10-line viewport with an internal `ScrollPane`. `measureWrappedLines` is the
  desktop stand-in for `measureVisualLineCount` (JavaFX `Label` has no
  `getLineCount()`), so it estimates wrapping from the measured text width.
- **Bubbles look like Android's**: user = `#2196F3` fill + white text, right
  aligned; assistant = `#E0E0E0` fill + black text, left aligned; both 16dp
  radius / 12dp padding, `MarkdownRenderer` with `accent = isUser` so code
  blocks / borders / links switch to the light-ink palette on the blue bubble.
  There is **no 「我 / AI」 header row and no per-bubble copy button** - copy /
  delete live in the context menu (`buildMessageMenu`), like Android's long-press
  popup.
- **Error / notice bubbles read `getError()` / `getNotice()`, never
  `getContent()`** - an error message's `content` is `""`, so the old code drew
  an empty bubble. They are centered, `error_bg` `#FFEBEE` + `#F44336` border /
  `notice_bg` `#F5F5F5` + `#9E9E9E` border.
- `buildMessageMenu(msg, copyOverride)` exists so tool-call cards (which have no
  `Message` of their own - they are split out of the assistant's `tool_calls`)
  can still copy `name + "\n" + rawArguments`.
- Reasoning card colors/copy match Android: `#E0E0E0` card, **no border**,
  16dp radius (same as the bubble, see "Message Card Shadow & Radius"),
  title `思考过程` / `思考中…` **preceded by an SVG brain
  icon** (`NovaIcons.BRAIN`, 13px `text_secondary`) at 12sp `text_secondary`,
  body Markdown at 12sp `text_secondary`, a `展开` / `收起` hint (text + SVG
  chevron, `FoldHint`) in `tool_name_color` pinned bottom-right and hidden
  when the text does not exceed the 2-line fold, plus the shared
  `createCardShadow()` effect.
- Tool cards: the status icon is an SVG (`NovaIcons.TOOL` for calls,
  `NovaIcons.CHECK` / `NovaIcons.ERROR` for results, tinted
  `#4CAF50` / `#F44336`); the fold hint is the same `FoldHint` widget, and it
  `consume()`s its click so the enclosing header handler cannot toggle twice.
  The card itself uses the shared `cardSurfaceStyle()` (radius + padding) **and**
  `createCardShadow()`, i.e. the same surface as the bubble and the reasoning
  card - they used to be the flat odd one out.
- Token usage badges are node rows (`usageBadgeNode`): SVG `ARROW_UP` /
  `ARROW_DOWN` per side plus, when there is a cache hit, the SVG `BOLT` and the
  percentage. `usageSignature()` (field values, not rendered text) is what goes
  into the item signature.
- A pure-image message (blank `content` + `images`) draws no bubble body; the
  image chips follow the bubble palette (`image_ref_user_bg` = translucent
  white on blue, `image_ref_bot_bg` = translucent black on grey).
- Colors are constants in `ChatPane` (`USER_BUBBLE_BG`, `AI_BUBBLE_BG`,
  `ERROR_*`, `NOTICE_*`, `TOOL_*`, `TEXT_SECONDARY` ...) copied from
  `colors.xml`, because the desktop module has no resource step; keep them in
  sync by name, not by eye.

### Desktop Markdown Rendering (`MarkdownRenderer`)

The desktop module has **no Markwon and no resource step**, so message bodies and
reasoning cards are rendered by a small JavaFX-only renderer: `Markdown` string
-> JavaFX node tree. Business rules stay in `:core`; the tokenizer it calls is
`:core`'s `CodeTokenizer` (the same language rules and the same O(n) single pass
Android uses - see "Code Block Syntax Highlight" above), so both ends highlight
code identically.

```
ChatPane#buildBubble            ─► MarkdownRenderer#render(content, USER_TEXT_COLOR|AI_TEXT_COLOR, 14,
                                                            isUser, bubbleContentWidth())
ChatPane#buildReasoningCard     ─► MarkdownRenderer#render(text, TEXT_SECONDARY, 12, false,
                                                            reasoningWidth())
        error / notice bubble   ─► plain Label (system text, never Markdown)
        tool call / tool result ─► plain monospace Label (never Markdown)
```

The trailing `contentWidth` argument is the usable width inside the bubble
(px), i.e. `bubbleMaxWidth() - 2 * BUBBLE_PADDING` for bubbles and
`reasoningWidth()` for reasoning cards — see "Desktop Adaptive Width" below.

Blocks supported: headings / fenced code blocks (highlighted via
`CodeTokenizer.Token` + a per-token-class color map) / unordered, ordered and
task lists / quotes / GFM tables / rules / paragraphs. Inline: bold, italic,
strikethrough, inline code, links.

Rules to keep when touching this code path:

- **Never let an unterminated marker eat the rest of the text.** A half-streamed
  `**` or backtick is the normal state while a reply is in flight: when a closing
  marker is missing, the marker character is emitted literally and the scan
  continues. Streaming text therefore renders as an exact prefix of the finished
  output.
- The renderer is **single pass with no regex backtracking** (it is rebuilt every
  80 ms during streaming, like the Android path). `isTableSeparator` is the only
  place using a regex, and only per cell against a bounded `-+` shape.
- `_` italics needs the `snake_case` boundary check (`boundaryOk`): an identifier
  like `foo_bar_baz` must not become italic. `*` skips the check on purpose.
- Soft-wrapped lines inside one paragraph merge with a space **only when both
  sides are ASCII**; a CJK side joins with no separator (`joinSoft`).
- Table cells are a fixed width per render so a long cell wraps instead of
  stretching the bubble into a horizontal scroll — same intent as Android's
  ZWSP insertion in `MarkdownUtils#preprocessMarkdown`. The width is
  `contentWidth / columnCount` when the caller passes a bubble's usable width
  (`MarkdownRenderer#render(..., contentWidth)`), and falls back to
  `TABLE_CELL_DEFAULT_WIDTH` (200) when the width is unknown (0) — never guess
  from screen size. `ChatPane` passes `bubbleContentWidth()` for bubbles and
  `reasoningWidth()` for reasoning cards.
- **The optional `contentWidth` argument must stay optional.** `render(md, color,
  size)` / `render(md, color, size, accent)` still exist and pass `0`, so the
  default 200px cell keeps working for any other caller.
- `MarkdownRenderer#render` returns `null` for empty input or when nothing is
  visible; callers skip adding a node (a pure-image / empty-assistant bubble
  stays bubble-less). `renderReasoningBody` still falls back to an empty `Label`
  so the reasoning card keeps its height.
- **The `accent` flag is the user-bubble palette** (Android's second Markwon
  instance, `userMarkwon`): `true` swaps code-block background to
  `user_code_block_bg` `#1976D2`, borders / rules / list markers to light inks
  and drops syntax highlighting (white monospace ink instead) — the dark
  `syntax_*` inks are unreadable on the blue bubble. It is a **style** flag, not
  a business flag; never branch on `Message` fields inside the renderer.
- Reasoning text is rendered with the AI-side palette at 12sp /
  `TEXT_SECONDARY`, matching Android's "same Markwon instance for reasoning".
- Colors are constants in the class (`CODE_BG`, `CODE_BORDER`, `RULE_COLOR`,
  `CODE_*_ACCENT` ...); the desktop module has no `colors.xml` to read.

### Desktop Adaptive Width (`ChatPane`)

Bubble / card widths used to be **hardcoded pixel constants** (`BUBBLE_MAX_WIDTH
= 520`, `SYSTEM_BUBBLE_MAX_WIDTH = 460`, `TOOL_CONTENT_MAX_WIDTH = 420`,
`REASONING_MAX_WIDTH = 300`). At the default 1080x720 window that looked fine,
but once the window was maximized / fullscreen the scroll pane stretched while
the bubbles stayed at 520 — half the width went unused, and table cells were
still pinned to 200px.

The widths are now derived from the **viewport width** on every render:

```
availableWidth()  = scrollPane.getViewportBounds().getWidth() - MESSAGES_H_PADDING
adaptiveWidth(r, min, max) = clamp(availableWidth() * r, min, max)
      availableWidth() <= 0 (not laid out yet)  -> min  (the old fixed value)

bubbleMaxWidth()      = adaptiveWidth(0.78, 520, 1100)
bubbleContentWidth()  = bubbleMaxWidth() - 2 * BUBBLE_PADDING  -> table cells
systemBubbleMaxWidth()= adaptiveWidth(0.68, 460, 900)
toolContentWidth()    = adaptiveWidth(0.80, 420, 880)
reasoningWidth()      = adaptiveWidth(0.58, 300, 640)
```

```
scrollPane.viewportBoundsProperty() ─► resizeDebounce (180 ms PauseTransition)
                                          │
                       applyWidthIfChanged(): currentWidthBucket() != widthBucket?
                                          │ yes
                       widthBucket = bucket; renderMessages()
                                          │
                       itemSignature(item) starts with widthBucket + "|"
                       -> every width-dependent node is rebuilt, unchanged ones reused
```

Rules to keep when touching this code path:

- **`widthBucket` must be part of `itemSignature`.** Without it `renderMessages()`
  would judge every item "unchanged" and hand back the cached node, so the bubble
  width would stay frozen at the old value forever after the window grew. The
  bucket is `availableWidth() / WIDTH_BUCKET_PX` (8 px) so a drag only rebuilds
  when it really crosses a bucket.
- `renderMessages()` assigns `widthBucket = currentWidthBucket()` at its start.
  The first paint therefore already uses the real bucket; leaving it at the
  initial `-1` would make the debounce fire one extra full rebuild right after the
  first layout.
- **Never introduce a bare pixel constant again** for a bubble / card / table
  width. Add a ratio + `MIN` (equals the pre-adaptive value) + `MAX` triple and
  call `adaptiveWidth(...)`. `MIN` is what keeps a narrow window looking exactly
  like it did before.
- `availableWidth() <= 0` means "not laid out yet" (first bind, view not measured)
  and every helper returns its `MIN`. Never fall back to display metrics or
  `maxWidth` — that would lay out to a wrong width.
- The resize listener is debounced with `PauseTransition` (`RESIZE_DEBOUNCE_MS =
  180`) because `viewportBoundsProperty` fires on **every frame** while the border
  is dragged; rebuilding the whole tree per frame is far slower than the render.
  `shutdown()` stops the debounce (it would otherwise touch a destroyed control).
- Width-dependent *measurements* must use the same helper as the widget:
  `measureWrappedLines(content, monoFont, toolContentWidth())` and
  `toolTextNode(content, contentWidth)` share one value — reading two different
  constants (the pre-fix state) makes the fold hint disagree with the label.
- `MarkdownRenderer#table` divides `contentWidth` by the column count, so a wide
  bubble gets wider table cells and a new column count re-divides them. Passing
  `0` (width unknown) falls back to `TABLE_CELL_DEFAULT_WIDTH` (200).
- This touches layout only: no content, span, theme or `TableTheme` value changes,
  and the fold rules (`COLLAPSED_*` / `EXPANDED_*`) stay as they are.

### Desktop Busy State & Stop Button (`ChatPane`)

The desktop chat page used to switch `stopButton` inside the `send()` callbacks only:

```
send()                      stopButton.setDisable(false)
  -> POST / returns         stopButton.setDisable(true)      <- a few ms later
```

So the stop button was effectively never clickable, and nothing on screen said the
session was generating. Now one helper owns all three widgets:

```
private void refreshBusyState() {
    busy = serverInProgress || sendInFlight || (streamingMessage != null
                                                && !streamingMessage.isStreamSettled());
    stopButton.setDisable(!busy);
    sendButton.setDisable(busy);
    busyLabel.setVisible(busy);  busyLabel.setManaged(busy);
}
```

| Source | Set by | Cleared by |
|--------|--------|------------|
| `serverInProgress` | `applySessionDetail()` (`GET /session/:id` 的 `in_progress`, 3 s 轮询每轮都回), `openSession()` (列表里的 `session.isInProgress()`) | 同上一句的 `false`；`stop()` 里立即置 false |
| `sendInFlight` | `send()` 发出 `POST /` 之前 | `sendMessage` 的 `onSuccess` / `onError`，`stop()` |
| `streamingMessage` | `ChatStreamHelper.Callback#onStreamingMessage` | 同一回调传 `null`，`stopStreamHelper()` |

Rules to keep when touching this code path:

- **三个控件只有一个开关入口**（`refreshBusyState()`）。不要再在 `send()` /
  `onSuccess` / `stop()` 里各写一次 `setDisable(...)` —— 那正是原来停止按钮
  永远按不下去的原因。
- **判据必须和 Android 的 `isInProgress` 对齐**（那边它驱动「发送按钮变停止
  按钮」）：SSE 尾部项 + 服务端 `in_progress` + 发送请求在飞，三者缺一不可。
  只看 SSE 会漏掉「刚发出、还没收到第一个 delta」那几秒；只看轮询 `in_progress`
  会让停止后的复位晚 3 秒。
- **冻结中的尾部项（`isStreamSettled()`）不算忙碌**：`done(complete=true)` 之后
  服务端已经落库，只差两次往返把正式消息拉进历史，这时按「停止」只会在本就
  结束的会话上打一发 `POST /stop`（409）。
- **换会话要把两个字段一起重置**（`serverInProgress` 取新会话列表带的那份，
  `sendInFlight` 置 false），否则上个会话的可点击停止按钮会带到新会话上。
- `stop()` 的局部状态立即生效（`clearStreamBuffer()` + 清两个标志 + 刷新），
  不再等 `POST /session/:id/stop` 的回复——否则点下去要一次往返才见到变化。
  `409 Session is not in progress` 走 `onError` 分支只写状态栏，不改按钮状态。
- 状态标签「生成中…」放在动作栏**左侧**（`busyLabel` + spacer + 右侧按钮组），
  **绝不塞进 `sessionTitleRow`**——那行只承载标题，见 "Chat Toolbar Session
  Info (collapsible)"。标签文案走 `DesktopStrings`（`生成中…` -> `Generating…`）。

### Desktop Session Switch Caching (`ChatPane`)

Switching sessions used to cost two serial round trips plus a full re-render.
`ChatPane` now keeps three caches; each has its own invalidation rule.

| Cache | Key | Holds | Invalidated by |
|-------|-----|-------|----------------|
| `snapshots` (`SNAPSHOT_LIMIT = 5`, LRU) | `baseUrl + "|" + sessionId` | messages, paging cursors, and the rendered node list | session emptied (`messages.isEmpty()` removes the entry) |
| `imageLoaders` (`IMAGE_LOADER_LIMIT = 4`, LRU) | `baseUrl + "|" + sessionId` | `DesktopImageLoader` (memory thumbnails + pool) | LRU eviction (`shutdown()`), `shutdown()` on close |
| `lastListSignature` in `DesktopApp` | - | the session list's visible content signature | account change (`onAccountsChanged`) |

Rules to keep when touching this code path:

- A snapshot stores **rendered nodes as well as messages**. Render keys are
  session-scoped, so without the nodes a revisit still misses every key and
  rebuilds the whole tree (each message through `MarkdownRenderer`).
- A snapshot stores **only the history prefix** (`renderedHistoryCount`): the
  suffix is the streaming tail item, which is a transient state for the round in
  flight. Store it and the same content renders twice (tail bubble + history
  bubble) once the incremental refresh has pulled it into history.
- Restoring a snapshot must **not** run `loadInitialPage()`: that path replaces
  the list with the last page and would drop messages the user already paged
  up to. Use `refreshAfterRestore()` (detail check -> `fetchNewMessages()`), and
  fall back to `reloadMessages()` only when the server's `message_count` is
  smaller than the local cursor (cleared / reset session).
- `stashSnapshot()` runs at the **start** of `openSession()`, so the snapshot
  still holds the session being left. An empty message list removes the entry
  instead of saving one, so a cleared session cannot resurrect its old messages.
- Paging state is restored together with the messages (`currentSince`,
  `processedServerMessageCount`, `loadedServerIndices`); restoring only the
  message list would make the next incremental fetch re-pull or mis-window.
- `messagesRequestSeq` picks the winner among concurrent `replace` requests (the
  cold-switch path issues the last page in parallel with the detail request).
  Incremental (`replace=false`) requests never take a sequence number - a late
  append is harmless.
- `applySessionDetail()` writes back to `SessionStore` only when a field really
  differs: `getSession` + `updateSession` are a full JSON parse **and**
  serialize, and it ran on every switch.
- `DesktopApp#applySessionFilter` compares `listSignature(shown)` before
  `setAll`: `Session` has no `equals()`, so a 10 s auto refresh would otherwise
  tear down every `ListCell` (each re-reading the provider display-name JSON).
  The signature covers exactly what `SessionListCell` renders, and is reset to
  `null` on account change (an empty-list frame must not look "unchanged").
- `StreamSubscription#stop()` must **not** call `disconnect()` on the FX thread:
  it blocks while the worker is inside `readLine`. `stop()` only sets the flag
  and interrupts; the disconnect runs on a short-lived daemon thread.

### Desktop Packaging (`jpackage --type app-image`)

Desktop releases are packaged with **`jpackage --type app-image`**: the app
image carries its **own jlink-trimmed Java runtime**, so a user downloads the
zip, unzips and runs `Nova/bin/Nova` - no JDK on the target machine.

```
:desktop:desktopAppImageInput   Sync  jar + runtimeClasspath -> build/jpackage-input/
:desktop:desktopAppImage        Exec  jpackage --type app-image --name Nova
                                      --input build/jpackage-input
                                      --main-jar nova-desktop.jar
                                      --main-class Launcher
                                      --add-modules <runtimeModules>
                                      --dest build/jpackage  -> build/jpackage/Nova/
                                                                 (macOS: Nova.app)
:desktop:desktopAppImageSignMac Exec  codesign --force --deep --sign -   [macOS only]
:desktop:desktopAppImageZipUnix Exec  zip -r -y -q ... Nova              [Linux only]
:desktop:desktopAppImageZipDitto Exec ditto -c -k --keepParent Nova.app  [macOS only]
:desktop:desktopAppImageZipArchive Zip ...                               [Windows only]
:desktop:desktopAppImageZip     -     -> build/distributions/Nova-desktop-<platform>.zip
                                       (delegates to the one matching the build OS)
```

`distZip` / `distTar` (from the `application` plugin) are **disabled on
purpose**: those archives hold only jars + a start script and still need a JDK 17
on the user's machine. The `application` plugin stays because `:desktop:run` and
the `mainClass` / `applicationName` wiring are still used.

Rules to keep when touching this code path:

- **`--add-modules` is not optional.** Without it jpackage falls back to jlink's
  `ALL-DEFAULT` set, which is chosen by "modules that export an API" - provider
  modules (`jdk.crypto.ec` for HTTPS/TLS, `jdk.unsupported` for
  `sun.misc.Unsafe`) are silently dropped and the app dies at runtime with a
  handshake failure / `NoClassDefFoundError`. `java.desktop` is needed for
  `javax.imageio` (bubble thumbnails) and `javax.sound.sampled` (voice
  recording); `java.xml` comes from `javafx.graphics`.
- The provider modules are added **only when their `.jmod` exists** in
  `${java.home}/jmods`: trimmed JDKs may lack them, and naming a missing module
  fails the whole jlink step.
- `--main-jar` must be a **version-independent file name**
  (`tasks.named('jar') { archiveFileName = 'nova-desktop.jar' }`), otherwise
  every version bump silently breaks the jpackage argument.
- Every jar in `--input` ends up on the launcher classpath except the main jar
  (`jdk.jpackage.internal.LauncherData#initClasspath`), so the flat `Sync` of
  `jar` + `runtimeClasspath` is all the packaging needs - no manifest Class-Path,
  no launcher script.
- `--app-version` accepts only dotted numbers. `NovaVersion.VERSION` /
  `versionName` carry a `-dev` / `-<short sha>` suffix, so the build script takes
  only the leading `\d+(\.\d+){0,2}` prefix; the full version string lives in the
  CI-assigned asset name, never in the image metadata.
- **jpackage cannot cross-build, so CI builds one package per platform.**
  `build-desktop` is a matrix over three runners (ubuntu-latest / windows-latest
  / macos-15-intel = x64); each uploads
  `nova-desktop-<tag>` and the release job downloads them with
  `pattern: nova-desktop-*` + `merge-multiple: true`. The `tag` in the matrix
  **must** equal `platformTags` in `desktop/build.gradle`
  (`linux-x64` / `win-x64` / `mac-x64`) - the artifact `path` is
  built from it, and the rename step strips the `Nova-desktop-` prefix.
  Adding a platform means touching both places plus the release-notes table and
  the `gh release create` file list.
  The `macos-15` (arm64) runner was dropped: it sat in the queue for many minutes
  on every run (`Waiting for a runner to pick up this job...`) and held up both
  `prerelease` and `release`. `platformTags` still maps `mac-aarch64 -> mac-arm64`
  so a local build on an Apple Silicon Mac keeps working; only the CI matrix lost
  that row. Do not re-add it without checking the runner queue first.
- **Do not zip every platform with Gradle's `Zip` task.** Gradle's copy/archive
  machinery **dereferences symlinks** (GHSA-43r3-pqhv-f7h9) and does not keep
  Unix exec bits. On macOS that breaks `Nova.app` (bundle layout + 0755 launcher
  + signature), and on Linux `bin/Nova` and `runtime/bin/java` must stay 0755.
  So: macOS -> `ditto -c -k --keepParent`, Linux -> `zip -r -y -q`, Windows
  (no permission bits at all) -> the Gradle `Zip`. `desktopAppImageZip` is a
  plain delegating task that picks the right one from the build OS - never call
  the platform sub-tasks from CI directly.
- **macOS needs the ad-hoc signature before zipping**
  (`codesign --force --deep --sign -`). Without any signature the kernel refuses
  to start the bundle on Apple Silicon; with only an ad-hoc one Gatekeeper still
  warns, so the README tells users to right-click -> Open (or
  `xattr -dr com.apple.quarantine Nova.app`). There is no Developer ID in CI -
  do not invent a `--mac-signing-key-*` argument, and do not drop the ad-hoc
  step as "useless" (it is what makes the arm64 bundle runnable at all).
- `--mac-package-identifier net.wsdjeg.nova` is passed only on macOS
  (`isMacOs`), otherwise jpackage derives the id from the main class name.
- `-Dfile.encoding=UTF-8` is passed as a `--java-options`: the bundled runtime
  must not inherit an unknown default charset from the target machine.
- The Windows `Zip` task uses `archiveVersion = ''` - the root project has no
  version and Gradle would otherwise append `-unspecified`.

### Desktop Logo (`NovaLogo` / `NovaLogoWriter`)

The desktop app shows the **same Nova "N" logo** as Android. Android's logo is a
vector drawable (`app/src/main/res/drawable/ic_launcher_about.xml`), which the
desktop build cannot reference - `:desktop` has no AAPT and no resource step -
so the same geometry is redrawn with Java2D:

```
NovaLogo             render(size) -> BufferedImage   (AWT drawing, no FX thread needed)
                     image(size)  -> JavaFX Image    (about page, 64px)
                     applyTo(stage)                  (16/32/48/64/128/256 window icons)
NovaLogoWriter       main(outputDir): nova.png (512) / nova.ico (16..256) / nova.icns
                     called by :desktop:desktopIcon (JavaExec, headless)
:desktop:desktopIcon -> build/jpackage-icon/  --->  jpackage --icon <per-OS file>
```

Geometry: 200 x 200 viewport, corner radius 16. Colours: `#0D1117 -> #1F2937`
background, `#00C2FF -> #4DB8E8` left bar, `#9B6EF6 -> #6C5CE7` right bar,
`#00C2FF -> #6C5CE7` diagonal.

Rules to keep when touching this code path:

- **The geometry and colours are a copy of the Android vector.** Coordinates
  above must stay identical to `ic_launcher_about.xml` (bars at `±25..±43.75`,
  `y -50..50`, diagonal `-8.33`); changing one end means changing the other, or
  the two clients stop looking like the same product.
- **Do not commit a binary png / ico / icns.** They are produced at build time
  from the same code, so a logo edit can never leave a stale image behind.
- Drawing is Java2D (not JavaFX `Canvas` + `snapshot`) so the build-time main
  can call it without an FX toolkit, and `desktopIcon` passes
  `-Djava.awt.headless=true` because CI runners have no display.
- `applyTo(stage)` is for **every** stage: the main window plus each secondary
  window (in `DesktopApp#newOwnedWindow`, and the WeChat / Lark login stages in
  `AccountEditorPane`). A stage created without it shows the Java default icon in
  the taskbar / Dock.
- All icon sizes are handed to `getIcons()` at once - a single size gets scaled
  and looks blurry in either the 16px title bar or the 256px taskbar.
- `--icon` takes the format of the **build** OS: `nova.ico` on Windows,
  `nova.icns` on macOS, `nova.png` on Linux. `desktopIcon` always writes all
  three, so one directory feeds all four CI runners.
- The ico keeps BMP (DIB) entries for small sizes and a PNG entry for 256 -
  real Explorer / taskbar compatibility plus a sane file size. Each DIB needs
  the AND mask rows even though 32-bit alpha ignores it.
- The about page logo is 64px, the same as the `ImageView` in
  `activity_about.xml`; about window height was raised to 420 to fit it.

---

## Notes

1. versionCode/versionName are in `app/build.gradle`.
2. INTERNET permission is required for network requests.
3. JDK 11+ is required for building.
4. Dark mode is supported (values-night/).
5. Reasoning (`reasoning_content`) is a separate channel from `content` - see
   "Reasoning Content Data Flow" above before touching message rendering.
6. Subscription quota (`GET /quota`) and reasoning effort
   (`PUT /session/:id/reasoning`) are independent from Nova's local token usage
   counters - see "Reasoning Effort & Subscription Quota" above.
7. Account card structure, the enable/disable switch and the connection-status
   probe are described under "Account Card Layout" - keep `AccountAdapter`,
   `item_account.xml` and the desktop `AccountManagerPane` in sync.
8. Provider `display_name` is render-only; the module name stays the primary key on
   every path - see "Provider Display Name" above before changing any provider text.
9. The WeChat login entry lives in the account editor (`AccountEditActivity`), not in
   the app settings: credentials are stored per server, so each account logs in
   separately - see "WeChat Login Entry (per account)" above.
10. Lark user authorization is the second per-account entry in `AccountEditActivity`
   (`ll_lark_section`). It uses an `authorize_url` + `POST /lark/login/code` instead
   of a QR code, and `202` only means "code accepted" - see "Lark User Authorization
   Entry (per account)" above.
11. Images are path references, never bytes: upload first, then send the returned
   path in `POST /`'s `images`. Pure-image turns have an empty `content`, so every
   emptiness check on the send/render path must consider `images` too - see
   "Image Attachments" above.
12. Bubble thumbnails need pixels the server does not inline: they come from
   `GET /session/:id/file?path=` (`FileApi`) through `SessionImageLoader`, with the
   file-name chip as placeholder / fallback so a missing endpoint only degrades -
   see "Bubble Image Thumbnails" above.
13. Voice input mode is a client-side preference in `SettingsActivity`
   (`SettingsManager.VOICE_AUTO` / `_SERVER` / `_LOCAL`): auto tries
   `POST /asr` (`AsrApi`, `ChatVoiceRecorder` captures the WAV) and silently
   falls back to local Vosk / system recognition on `404`; server-only keeps the
   attempt and explains the 404 instead of downgrading; local-only never records
   or uploads. `503` always shows the server's error text - see
   "Server-Side Speech Recognition" above.

