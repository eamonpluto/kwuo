# Kwuo: start here
Android terminal that reads like a chat. Kotlin + Compose. To save tokens, read this and TASKS.md, then only the SPEC.md sections a task names.

## Hard rules
- Real PTY, real shell, no loss of function. Nothing runs without the user's action.
- Guesses never change what a command does. Smart match only chooses catalog ids.
- Never store or send hidden (echo-off) input. No secrets in the repo.
- Shell-quote every value put into a catalog blank.
- Do not copy GPL code from termux-app. terminal-emulator and terminal-view are Apache 2.0.

## Ask the human for
Name clearance, licence, application ID, signing keys, developer verification, API keys, spending, testers.

## What is here
| Path | State |
|---|---|
| shell/kwuo.bash | Tested on desktop bash (tests/test_shell.py), not on Android |
| tests/fixtures/session.bin | Real byte stream from that test, nonce `test123` |
| core/MarkSplitter.kt | Draft, never compiled |
| data/catalog.json, data/risk_cases.json | Seed data, commands not device-tested |
| res/ | Adaptive icon, not rendered |
| design/kwuo.html | Look and interaction only; logic is simulated, do not port |

## One proposed change to SPEC §8.1
Split marks out of the byte stream *before* the emulator (MarkSplitter) instead of patching it. Verify ordering and full-screen behaviour in the first spike.

## Mark protocol
`ESC ]133;A|B|C;k=NONCE BEL`, `ESC ]133;D;EXIT;k=NONCE BEL`, `ESC ]7777;NONCE;cwd|env|cmd;BASE64 BEL`

## Token saver
The SVGs in design/ carry a large embedded provenance block. Copy them as files and do not print them into context. The icon shapes are already in res/.
