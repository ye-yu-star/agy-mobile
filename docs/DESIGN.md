# Design System: agy-mobile

## 1. Visual Theme & Atmosphere
`agy-mobile` is a mobile-native AI coding harness and sandbox terminal client. Its visual atmosphere is **Daily App Balanced (Density 6)** with **Controlled Asymmetric Clarity (Variance 4)** and **Fluid Spring Physics (Motion 5)**.

The interface feels like a precision engineering instrument — clinical, calm, and tactile. Information hierarchy is communicated through calibrated neutral Zinc/Slate tonal steps, strict typographic weight contrast, and crisp 1dp structural borders rather than decorative shadows or glowing gradients.

## 2. Color Palette & Roles

### Dark Mode (Primary Precision Zinc/Slate)
- **Obsidian Zinc** (`#09090B`) — Deepest canvas background (never pure `#000000`)
- **Carbon Surface** (`#111114`) — Top bar, navigation drawer, and bottom composer surface
- **Slate Card** (`#16161A`) — Agent message cards, plugin cards, and elevated sheets
- **Elevated Zinc** (`#1E1E24`) — Interactive pills, chips, and secondary containers
- **Hover / Active Zinc** (`#27272E`) — Pressed states and subtle progress tracks
- **Chalk Ink** (`#F4F4F5`) — Primary foreground text (high legibility)
- **Muted Zinc** (`#A1A1AA`) — Secondary labels, metadata, and timestamps
- **Hairline Zinc** (`#27272A`) — 1dp structural borders and dividers
- **Mineral Teal (Single Accent)** (`#2DD4BF`) — Primary interactive accent (saturation < 80%), active indicators, primary CTAs, focus rings
- **Deep Teal Container** (`#112E2B`) — Selected pill/chip fill and user bubble container (`#133430`)
- **Amber Warning** (`#F59E0B` on `#2E210A`) — Context window >70% warning, unauthenticated notices
- **Crimson Danger** (`#F87171` on `#351417`) — Context window >90% critical alert, errors, destructive confirmations

### Light Mode (Clean Architectural Neutral)
- **Alabaster Canvas** (`#FAFAFA`) — Primary background surface
- **Pure Paper** (`#FFFFFF`) — Agent cards, plugin cards, and modal sheets
- **Soft Zinc** (`#F4F4F5`) — Top bar, drawer, and composer surface
- **Subtle Slate** (`#E4E4E7`) — Interactive pills and progress tracks
- **Charcoal Ink** (`#18181B`) — Primary text (Zinc-950 depth)
- **Muted Steel** (`#52525B`) — Secondary text, metadata, and descriptions
- **Whisper Border** (`#E4E4E7`) — 1dp structural lines
- **Mineral Teal (Single Accent)** (`#0F766E`) — Primary interactive accent (saturation < 80%), CTAs, active states
- **Mist Teal Container** (`#CCFBF1`) — Selected chips and active navigation highlights
- **Amber Warning** (`#B45309` on `#FEF3C7`) — Context window >70% warning
- **Crimson Danger** (`#B91C1C` on `#FEE2E2`) — Context window >90% critical alert and destructive actions

## 3. Typography Rules
- **Display & Headings:** Clean geometric Sans-Serif (`SansSerif`), tight tracking (`-0.2sp` to `-0.3sp`), weight-driven hierarchy (`SemiBold` / `Medium`), never screaming oversized headers.
- **Body Copy:** `15sp` (`bodyLarge`) with relaxed `23sp` line height for comfortable mobile reading; secondary body `14sp` / `21sp`.
- **Monospace (Strict Numeric & Code Rule):** `FontFamily.Monospace` with tabular numerals (`fontFeatureSettings = "tnum"`) is **mandatory** for all token counts, cache hit percentages, context window ratios, durations, file paths, tool JSON parameters, and code blocks.
- **Touch Targets:** Every interactive button, chip, capsule, and icon action enforces a minimum `44dp` touch target.

## 4. Component Stylings
- **Top Capsule Bar:** Single compact pill showing pure model element name + effort (`Neon · Low`) paired with active workspace name, flanked by drawer trigger, context/token badge, and new-chat action.
- **User Message Bubble:** Asymmetric rounded corners (`16dp / 4dp / 16dp / 16dp`), tinted with deep neutral/teal container, accompanied by a lightweight action row (`复制` / `编辑重发`).
- **Agent Message Card:** Full-width structured surface with 1dp hairline border, native Compose Markdown rendering (headings, bold/italic, inline code, lists, blockquotes, tables, clickable URLs, syntax-labeled copyable code blocks), wrapped in `SelectionContainer` for free text selection, with a compact footer (`复制全文` / `重新生成` + duration + step tokens + cache hit rate).
- **Tool Step Card:** Collapsible monochrome-accented surface with status pill, monospaced tool name, copyable parameter JSON & output blocks, and full-screen inspection modal for long outputs.
- **Composer & Smart Overlays:** Floating-above overlays for `/` slash command autocomplete and `@` workspace file quick-reference; interactive permission mode capsule (`Plan` / `Review` / `Accept Edits` / `Auto`) opening a bottom sheet.
- **Plugin Marketplace (`agy-market` style):** Segmented 3-tab switch (`插件市场` / `已安装` / `MCP 扩展`), live keyword search, category filter capsules, GitHub URL install dialog, capability badges (`纯声明式技能` / `常驻规则` / `MCP`), and clear empty/loading/fallback states.

## 5. Layout Principles
- **Mobile-First Single Column:** Strict single-column vertical flow with zero horizontal overflow; code blocks and tables scroll horizontally inside bounded containers.
- **Clean Spatial Zones:** No overlapping text or floating clutter; the "scroll to bottom" FAB appears smoothly only when scrolled away from the latest message.
- **Edge-to-Edge IME Handling:** `WindowInsets.ime.union(WindowInsets.navigationBars)` ensures smooth keyboard lift with zero double bottom padding.

## 6. Motion & Interaction
- **Spring Physics:** `spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)` for expand/collapse, FAB reveal, and sheet transitions.
- **Hardware-Accelerated Transitions:** Prefer `fadeIn` / `fadeOut` / `slideInVertically` / `scaleIn` over layout-thrashing animations.
- **Restrained Feedback:** Concise snackbar/toast feedback on copy, pin, rename, and install actions.

## 7. Anti-Patterns (Banned)
- **No pure black (`#000000`)** anywhere in the UI.
- **No AI purple/blue neon glows**, outer glow shadows, or oversaturated gradients.
- **No emojis** in UI chrome, labels, or buttons.
- **No truncated raw model slugs** (e.g. `gemini-4-hydroge...`) in top bar or model picker — always display pure element/series names (`Neon`, `Carbon`, `Hydrogen`, `Opus 5.5`, `Sonnet 5.5`, `Orchestrator`).
- **No fabricated metrics** or fake placeholder statistics.
- **No generic serif fonts** or `Inter` in dashboard/terminal surfaces.
- **No destructive one-tap deletes** — conversation deletion always requires explicit confirmation.
