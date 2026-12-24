# Kwuo: product and technical specification

**Version:** 1.0 (build handoff) (draft) · **Date:** 24 December 2026 · **Platform:** Android
**Name:** Kwuo (Igbo, roughly "say it"). Trademark clearance not yet done.

> Kwuo is a terminal that reads like a chat. Each command is a message, each result is a reply, and the full terminal is always one tap away.

---

## 1. Summary of key decisions

| # | Decision | Reason |
|---|----------|--------|
| D1 | One thread, not a chat pane beside a terminal | The main differentiator, and it suits narrow screens |
| D2 | A real PTY and real shell underneath | No loss of function |
| D3 | Ship outside Google Play first | Play's rules conflict with a local package manager (§4) |
| D4 | Reuse Termux's Apache-2.0 terminal libraries, write our own app | Avoids inheriting GPLv3 through the app code |
| D5 | Our own package repository | Termux binaries are built for Termux's install path |
| D6 | No generative AI; a decision model may choose from vetted actions (opt-in) | Low cost, cannot invent commands; app works without it |
| D7 | Phase 0 needs no packaging and no server | Tests the core idea cheaply |

## 2. Product

### 2.1 Primary user
Everyday users who have never used a terminal. Technically curious people are the early testers, and must lose no power.

### 2.2 Goals
1. A first-time user can list files, install a package and run a script without reading documentation.
2. An experienced user loses nothing: pipes, job control, `vim`, `tmux`, `ssh` all work.
3. The app is fully useful with no network (after packages are installed).

### 2.3 Non-goals for v1
Generative AI chat or agents, graphical Linux desktops, root features, iOS, cloud-hosted shells, accounts, sync, plugin marketplace.

### 2.4 Success measures (targets to validate, not benchmarks)
- 4 of 5 test users complete the five core tasks (§13) unaided.
- Time from install to first successful command under 2 minutes.
- Experienced testers need the raw terminal only for full-screen programs.

## 3. Landscape

| Product | What it is | What it means for us |
|---------|------------|----------------------|
| Termux | Local terminal and package environment | The function bar we must meet |
| Android Linux Terminal | Debian VM built into some Android devices | Strong on supported phones; not on all. AVF's VM APIs are not open to ordinary third-party apps, so we can't build on it |
| Shelly | Chat beside terminal, with AI | Validates demand; our difference is a single thread |
| TermAI | Split-screen terminal and AI chat | Same |
| Cosyra | Paid cloud terminal | Different model: remote, not local |

Several products already combine AI and terminals. Kwuo deliberately stays out of chat AI and competes on **interaction design**.

## 4. Platform constraints

### 4.1 Executing downloaded binaries
Apps targeting Android 10 (API 29) or later cannot `exec()` files in their writable home directory. There are two routes:

- **A. Target API 28.** Execution works normally. This rules out Google Play.
- **B. `system_linker_exec`.** Route every exec through the system linker (used by Termux's Play build). Termux maintainers reported open issues with it and said it violates Play policy.

### 4.2 Google Play
- Play forbids apps downloading executable code (including `.so` files) from outside Play. The exception for interpreted or VM code does not cover a native package manager.
- New apps and updates must target API 36 or higher.
- Updates without 16 KB page-size support are refused from 1 February 2027.

**Decision:** v1 uses route A, distributed as a signed APK (GitHub Releases, then F-Droid). A Play edition is a separate later product, probably SSH-only plus bundled tools.

**Risk:** route A depends on Android continuing to install and run API-28 apps. Keep all exec calls behind one interface (§7.2) so route B can be swapped in.

### 4.3 Developer verification (affects sideloading)
- Enforcement began 30 September 2026 in Brazil, Indonesia, Singapore and Thailand, for participating stores.
- Global rollout begins January 2027 and widens over several months to other install sources.
- Unregistered apps will need ADB or an "advanced flow" with a one-day wait.

**Action:** verify the developer identity and register the package name **before** the first public release. A free limited-distribution account (up to 20 devices) can cover early testing.

### 4.4 Process killing
Android 12+ can kill child processes (limit of 32 across all apps, plus high-CPU ones). A foreground service helps keep the app alive but does **not** exempt its child processes. Android 14+ has a developer option, "Disable child process restrictions". Some phone makers add their own killing.

**Requirements:**
- Run sessions in a foreground service with a persistent notification.
- Offer an explicit, user-controlled wake lock.
- When a session dies with signal 9, show a plain explanation and the fix for that Android version. Never fail silently.
- Never claim background jobs are guaranteed.

## 5. Licensing

| Component | Licence | Use |
|-----------|---------|-----|
| `terminal-emulator`, `terminal-view` | Apache 2.0 | Reuse and patch, keep notices |
| `termux-app` (rest) | GPLv3 only | Do not copy unless Kwuo is GPLv3 |
| `termux-shared` | MIT with GPLv3 and GPLv2+Classpath exceptions | Check file by file |
| `termux-packages` build scripts and recipes | Check repository and each package | Each binary we ship has its own licence |

Distributing GPL binaries (bash, coreutils and so on) means offering the corresponding source. Publish our build repository and pinned commits from day one.

**Open choice:** app licence. Recommendation: GPLv3. It suits this community, removes reuse friction, and builds trust for a tool that can run anything. Choose Apache 2.0 only if a closed edition is planned.

## 6. Interaction specification

### 6.1 The block
One command makes one block.

| Field | Shown as |
|-------|----------|
| Command | Right-aligned bubble |
| Working directory | Small header, only when it changes |
| Output | Reply card, monospace, ANSI colour |
| Status | Running, succeeded, failed (exit code), stopped |
| Actions | Copy, run again, edit, share, collapse, open raw |

Output over 40 lines collapses to the first 5 and last 15 lines. Successful older blocks collapse to one line. Failed blocks stay open.

### 6.2 Composer
- A compact toggle sits inside the input row, `[ ⌘ | Ask ]`. **Ask** (plain words) is the default. It never changes by itself.
- Ask: typed text is matched to catalog actions and nothing runs until tapped. A typed command gets a "Run" button.
- ⌘: text goes to the shell exactly as typed.
- **While a command is running**, the composer switches to "Reply to `<program>`" and sends to its stdin. It shows Ctrl-C, Ctrl-D, Tab, Esc and arrow keys.
- Chips suggest paths, flags, history and next steps. Tapping a chip inserts text and does not run it.
- Autocorrect, auto-capitalisation and smart quotes are off.

### 6.3 Long-running commands
A shell can only run one foreground command. If the user sends a new command while one is running, they must be able to choose:

1. **Send as input** to the running program, or
2. **Keep it running and open a new shell.** The running session becomes a pinned job card. A new shell starts in the same directory with the exported environment captured at the last prompt.

Unexported variables, unsaved aliases and functions do not carry over. Say so once, in the UI. (The clickable prototype hides this problem; the real app can't.)

### 6.4 Full terminal mode
Switch automatically when a program enters the alternate screen (`vim`, `htop`, `less`, `tmux`), with a manual toggle for programs that don't. On exit, the thread gets a one-line summary block.

### 6.5 Interactive prompts
- `[y/N]`-style prompts may show buttons. Detection is a heuristic, so the text field always remains.
- When the terminal turns echo off (passwords), show a secure field. Never store, log or send that input anywhere.

### 6.6 Structured cards
Cards **add to** real output and never replace it.
- v1: directory listing (read by the app directly, not by parsing `ls` text), command-not-found with an install suggestion, failed command with copy and search actions.
- Later: `git status`, package install progress.
- Piped or redirected commands get plain output only.

### 6.7 Destructive commands
Parse the command line and warn on recursive delete, `dd`, `mkfs`, redirects over existing files, forced git operations, recursive permission changes, and piping downloads into a shell. Show what is affected where this can be computed.

This is a safety net, not a guarantee. It can't see inside scripts, aliases or remote hosts, and the UI must not suggest it can. There is no undo promise.

## 7. Architecture

```
┌─ UI (Kotlin, Jetpack Compose) ──────────────────────┐
│  Thread · Composer · Job cards · Full terminal view │
└──────────────┬──────────────────────────────────────┘
┌──────────────┴─ Domain ─────────────────────────────┐
│  BlockAssembler · RiskChecker · Suggestions         │
└──────────────┬──────────────────────────────────────┘
┌──────────────┴─ SessionService (foreground) ────────┐
│  Sessions · Terminal emulator · OSC parser · Store  │
└──────────────┬──────────────────────────────────────┘
┌──────────────┴─ ExecutionProvider ──────────────────┐
│  SystemShell │ LocalUserland │ SSH (later)          │
└─────────────────────────────────────────────────────┘
```

Sessions belong to the service, not the screen, so they survive rotation and app switching.

### 7.1 Repository layout
```
app/                 Compose UI
core-session/        service, sessions, block assembly
core-terminal/       patched Apache-2.0 emulator + JNI PTY
core-exec/           ExecutionProvider implementations
core-data/           Room database
core-catalog/        actions, keyword search, smart match client
match-proxy/         server for smart match
shell-integration/   bash, zsh, fish scripts
packages/            build pipeline and repo tooling
```

### 7.2 Core interface
```kotlin
interface ExecutionProvider {
    val id: String
    suspend fun prepare(progress: (Float) -> Unit)   // bootstrap, connect
    fun open(spec: SessionSpec): PtySession
}

data class SessionSpec(
    val cwd: String,
    val env: Map<String, String>,
    val cols: Int,
    val rows: Int,
)

interface PtySession {
    val output: Flow<ByteArray>
    val exit: Deferred<Int>
    suspend fun write(bytes: ByteArray)
    fun resize(cols: Int, rows: Int)
    fun signal(sig: Int)          // to the foreground process group
    fun isEchoEnabled(): Boolean
}
```

## 8. Block detection (the hardest part)

### 8.1 Shell integration
Use OSC 133 semantic prompt marks:

| Mark | Meaning |
|------|---------|
| `OSC 133;A` | Prompt starts |
| `OSC 133;B` | Command input starts |
| `OSC 133;C` | Output starts |
| `OSC 133;D;<exit>` | Command finished |

Add private marks for working directory, command text (base64) and exported-environment snapshot. Ship integration for bash first (4.4+ provides `PS0` for mark C), then zsh and fish. The emulator must be patched to report these marks.

### 8.2 Spoofing protection
Any program can print these sequences (for example, `cat` on a hostile file). Each session gets a random nonce, held in an **unexported** shell variable and required on every mark. Marks without it are treated as ordinary output. This stops accidental and static spoofing; it is not a defence against code already running with the user's permissions.

### 8.3 State machine
```
PROMPT ──C──> RUNNING ──D──> PROMPT
                │  alt screen on/off
                └──────> FULLSCREEN
```

### 8.4 Fallback
If no marks arrive (unsupported shell, nested shell, SSH host without integration), show a single live terminal block labelled "Live session". Never guess block boundaries.

### 8.5 Test cases that must pass
Progress bars using `\r`; cursor movement in non-full-screen programs; 100,000 lines of output; binary output; wide Unicode; multi-line commands and heredocs; background `&` jobs printing late; `exec bash`; nested `ssh`; Ctrl-C during output; screen rotation while running.

## 9. Local userland and "backend"

Kwuo's backend is mostly a **build pipeline and a static package repository**. v1 needs no application server.

### 9.1 Why we must build packages
Termux packages have the install prefix `/data/data/<package name>/files/usr` compiled in. A different app ID cannot use Termux's repositories. We must rebuild the bootstrap and every offered package, and host them.

**Pick the permanent, short application ID before the first build.** Changing it later means rebuilding everything and breaking installs.

### 9.2 Pipeline
1. Pin a `termux-packages` commit.
2. Set `TERMUX_APP__PACKAGE_NAME` to our ID.
3. Build in the official builder container, **aarch64 first**.
4. Check 16 KB ELF alignment.
5. Generate the apt index and sign it.
6. Generate the bootstrap archive from that repository.
7. Smoke-test on real devices.
8. Publish to static hosting with a CDN, staging then stable.

### 9.3 Initial package set
Keep it small: `bash coreutils grep sed gawk findutils tar gzip apt curl git openssh nano vim python nodejs-lts tmux htop jq`. Add by demand. Every package is an ongoing security-update duty.

### 9.4 Integrity
- Bootstrap checksum embedded in the APK.
- apt repository signature verification on.
- Signing keys kept offline or in a hardware-backed signer, with a written rotation plan.
- Show download sizes before installing.

### 9.5 Cost drivers
CI build minutes, storage and bandwidth. Measure after the first full build before promising a large catalogue.

## 10. Conversation-native features

These borrow habits people already have from chat apps. All run on the device with fixed rules; none use AI.

### 10.1 Reply to a result (signature feature)
Reply to any result block and the next command reads **that saved output** as its input. A newcomer gets the power of pipes without learning `|` first.

- The original command is **not** run again, so there are no repeated side effects.
- Implementation: write the block's output (ANSI codes stripped) to a private file and redirect it to stdin. Show the real line, for example `grep log < ~/.kwuo/b12.txt`.
- Offer chips suited to text: search, sort, first lines, count.
- Warn if the saved output was truncated. Commands that ignore stdin get no special handling.

Gesture: swipe a result right to reply. A ⋯ menu offers the same for discoverability and TalkBack. Show a one-time hint. Keep clear of Android's edge back gesture and test against text selection.

### 10.2 Pinned commands
Pin any command you sent. It stays in the chip row. Later: blanks to fill in, such as `ssh {host}`.

### 10.3 Plain-words preview
While typing, one line says what the command will do, built from a bundled dictionary of common commands and flags. Unknown parts are shown as unknown, never guessed. This helps with "what does this do?" before sending.

### 10.4 Conversations list (Phase 4)
Each session appears like a chat: folder or host name, last command, and a badge when a job finishes or fails.

### 10.5 Search and jump
Search the thread like a chat history, and jump between failed blocks.

### 10.6 Action catalog
A bundled, versioned list of vetted actions: plain label, command template, blanks (filled from pickers), keywords, risk level, required packages. Every entry is tested. It works offline with keyword search. Unrecognised commands show the closest actions; Ask mode does the same for any text. Nothing runs without a tap.

### 10.7 Smart match (decision model, opt-in)
Jev returns typed answers with probabilities. It **chooses**; it never writes commands.

- Uses: pick a catalog action from plain words; pick a likely fix for a failed command from a known list.
- Flow: keyword shortlist, then Jev chooses among those plus "none of these". A missed shortlist is a miss, so test recall.
- Close probabilities show up to three choices; low ones say "Not sure". Thresholds come from testing.
- Never used to judge whether a command is destructive. Local rules do that.
- Backend: `POST /v1/match {query, catalog_version}` returns `[{action_id, probability}]`. Our proxy holds the API key, applies per-device rate limits and does not log queries. Offline or on error, fall back to keyword search.
- Privacy: off until the user agrees; say that the typed words leave the phone. Error matching shows the output excerpt before sending.
- Cost estimate: $0.042 per million input tokens, output free. At an assumed 2,300 tokens a request, 600,000 requests a month is about $58, plus proxy hosting.
- Latency: vendor reports 70 to 500 ms; measure on mobile data.
- Ship gate: on 100 real tester requests it must clearly beat keyword search.

### 10.8 Ask mode (default)
Set by the composer toggle. Buttons and bubbles lead with plain labels and show the real command beneath. ⌘ mode shows commands only. Test that new users understand the ⌘ symbol.

### 10.9 Bin
Deletes made through Kwuo actions move items to a Bin with Restore. Typed `rm` stays permanent, and the UI says so.

### 10.10 Later ideas
Guided first tasks ("make your first file"), action packs (media, backup, coding), and saving a run of blocks as a new action.

### 10.11 Chat-style essentials
| Feature | Behaviour | Phase |
|---|---|---|
| Extra keys row (⌘ mode and full screen) | Tab, history, pipe, path symbols, Ctrl, Esc, arrows | 1 |
| Attach (+) | Copy a phone file into the current folder | 1 |
| Share to and from | Android share sheet for files and output | 2 |
| Result menu | Reply, copy, share, save as file | 1 |
| Search | Filter the thread, jump to failures | 2 |
| Notifications | A long job finished or failed | 2 |
| Text size and themes | Pinch to zoom, light and dark | 2 |
| Backup and restore | Export home folder and package list | 2 |
| Storage manager | What uses space, clear history, empty Bin | 2 |
| Home screen shortcuts | Run a pinned action, with confirmation in app | 3 |
| Saved servers | SSH hosts listed like contacts | 4 |
| Languages | Translated labels and catalog keywords | 4 |

## 11. Data model

```sql
CREATE TABLE session (
  id TEXT PRIMARY KEY, provider TEXT NOT NULL,
  title TEXT, cwd TEXT, created_at INTEGER, ended_at INTEGER
);

CREATE TABLE block (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES session(id) ON DELETE CASCADE,
  seq INTEGER NOT NULL,
  command TEXT, cwd TEXT,
  status TEXT NOT NULL,          -- running|ok|failed|killed|unknown
  exit_code INTEGER,
  started_at INTEGER, ended_at INTEGER,
  output_path TEXT,              -- file in private storage
  output_bytes INTEGER, truncated INTEGER DEFAULT 0,
  reply_to TEXT REFERENCES block(id) ON DELETE SET NULL
);
```

```sql
CREATE TABLE pin (id TEXT PRIMARY KEY, command TEXT NOT NULL, seq INTEGER);
```

Defaults: cap each block's saved output at 2 MB, total history at 200 MB, and offer "don't save history". After a process death, mark running blocks `unknown`; never pretend they finished.

## 12. Non-functional requirements

| Area | Requirement |
|------|-------------|
| Android | Minimum API 26 (proposed); test on 12 to 16+ |
| CPU | arm64 first |
| Speed | Keystroke echo under 50 ms; smooth scrolling while output streams |
| Memory | Virtualised thread; bounded emulator buffers |
| Accessibility | TalkBack labels, font scaling, 48 dp targets, status never by colour alone |
| Offline | All local features work offline |
| Privacy | No analytics without opt-in; never collect commands or output |
| Security | No exported components that can run commands; no auto-run from links, intents or clipboard; exclude SSH keys from backups |

## 13. Roadmap and exit criteria

**Phase 0: Prove the thread.** Compose app, `SystemShell` provider (Android's own `/system/bin/sh` and tools), blocks, composer, reply to a result, Ask mode, a small action catalog. No downloads. Because the system shell may not be bash, spike mark support first.
*Exit:* five testers can browse, edit and delete files; block detection is reliable.

**Phase 1: Real userland.** Own bootstrap, bash integration, `pkg install`, full-screen mode.
*Exit:* all §8.5 tests pass; five core tasks pass: first launch, install a package, fix an error, edit a file, run a server.

**Phase 2: Daily driver.** Pinned jobs and commands, plain-words preview, search, cards, risk checks, signal 9 guidance, accessibility. Developer verification done. Public beta.
*Exit:* testers use it for a week without returning to Termux for anything in scope.

**Phase 3: Smart match.** Proxy, opt-in, 100-request comparison, first-run guide.
*Exit:* smart match passes its ship gate or is dropped; 4 of 5 non-Termux users complete core tasks unaided.

**Phase 4: Reach.** SSH provider, conversations list, F-Droid, more architectures, evaluate a Play edition.

No dates are given: team size and weekly hours are unknown.

## 14. Risks

| Risk | Impact | Response |
|------|--------|----------|
| Block detection is flaky | Core idea fails | Spike it first; fall back to live terminal |
| Android tightens exec rules | Local packages break | Provider interface; route B; SSH |
| Package maintenance overwhelms | Stale, unsafe binaries | Small catalogue, automated rebuilds |
| Phone kills processes | Users blame the app | Detect and explain |
| Verification friction | Few installs | Register early |
| Thread gets long and tiring | Worse than a terminal | Collapse, search, jump to failures |
| Competitors move first | Less attention | Compete on design quality |
| Newcomers don't know what to type | Early drop-off | Chips, preview, pins; measure in testing |
| Smart match picks the wrong action | Lost trust | Show the command, confirm risky actions, offer alternatives |
| Jev price or service changes | Feature breaks | Proxy can swap providers; keyword fallback |

## 15. Open questions

1. **Name clearance.** A web search found no software using "Kwuo". That is not a trademark search. Get one, check domains and store listings, and have an Igbo speaker confirm meaning and pronunciation.
2. App licence: GPLv3 or Apache 2.0?
3. Permanent application ID and domain?
4. Who builds this, and how many hours per week?
5. Should Phase 0 include SSH, for users who mainly manage servers?

## 16. First tasks

- [ ] Clear the name; decide application ID and licence
- [ ] Spike: patch the emulator to report OSC 133 marks into a Compose list
- [ ] Spike: build a custom-prefix bootstrap for aarch64 and run it on a real phone
- [ ] Recruit five testers (mix of Termux users and non-users)
- [ ] Open developer verification registration

## Sources (checked 24 December 2026)

- Exec restriction: https://github.com/termux/termux-packages/wiki/Termux-execution-environment
- Termux Play build: https://github.com/termux/termux-app/discussions/4000
- Play policy: https://support.google.com/googleplay/android-developer/answer/18258653
- Target API and 16 KB (third-party summary, confirm with Google): https://apollotechstudio.com/guides/google-play-target-api-36
- Developer verification: https://developer.android.com/blog/posts/android-developer-verification-rolling-out-to-all-developers-on-play-console-and-android-developer-console
- 2027 rollout (third-party): https://appmama.app/blog/android-developer-verification
- Process killing: https://botmonster.com/coding/termux-android-linux-terminal-fdroid/
- Licences: https://raw.githubusercontent.com/termux/termux-app/master/LICENSE.md
- Custom package name: https://github.com/termux/termux-app
- OSC 133: https://learn.microsoft.com/windows/terminal/tutorials/shell-integration
- AVF APIs: https://android.googlesource.com/platform/packages/modules/Virtualization/+/cb0d45d1/javalib/
- Shelly: https://dev.to/ryoitabashi/i-cant-write-code-but-i-built-a-100000-line-terminal-ide-on-my-phone-2mcj
- TermAI: https://github.com/SURYA5489/TermAI
- Jev pricing: https://typesafe.ai/pricing
- Jev outputs: https://openrouter.ai/blog/insights/what-is-jev/
- Jev latency (vendor figures as reported): https://arxiv.org/pdf/2610.33775

Items not covered by these sources (performance targets, size caps, minimum API, package list, roadmap) are proposals to be tested.

## 17. Brand

- **Mark** (`kwuo-mark.svg`): a K made of a cursor bar and a prompt chevron, inside a chat bubble.
- **Lockup** (`kwuo-logo.svg`): wordmark drawn as paths, so no font is needed.
- **Colours:** marigold `#ffb629`, ink `#1d1b38`, indigo `#3d35a8`, light text `#eeedfa`.
- **Type:** Bricolage Grotesque (interface), Fira Code (terminal). Bundle them in the app.
- **Tagline:** "Say it. See it run."
- Still needed: Android adaptive and monochrome icons with safe-zone padding.

## 18. Instructions for the build agent

1. `kwuo.html` shows interaction and look only. Its shell, files and matching are simulated. Do not port its logic.
2. Start with the two spikes in §16. Report results before building further; if block detection is unreliable, stop and say so.
3. Follow the phases in §13 and meet each exit criterion with tests. "Production ready" means §8.5 and §12 pass on real devices.
4. Verify platform rules, versions and prices again before relying on them.
5. Ask a human for: name clearance, licence, application ID, signing keys, developer verification, API accounts, spending and user testing. Never commit secrets.
6. Record any departure from this spec and why.
