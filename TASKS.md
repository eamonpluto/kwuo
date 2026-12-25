# Tasks, in order. Finish "Done when" before moving on.
| # | Task | SPEC | Status | Done when |
|---|---|---|---|---|
| 1 | Gradle project, modules | 7 | Done | Empty app runs on a phone |
| 2 | PTY + Apache emulator, raw terminal screen | 5, 7.2 | Done | `vim` or `vi` usable |
| 3 | Compile and test MarkSplitter on the fixture | 8 | Done | Chunk-split tests pass |
| 4 | Spike: blocks in a Compose list (system shell; mksh needs its own hook or bash) | 8, 13 | Done (`52527a8`) | Boundaries reliable, or report why not |
| 5 | Spike: custom-prefix aarch64 bootstrap | 9 | Done | bash and apt run on device |
| 6 | Composer, ⌘/Ask toggle, keys row | 6.2, 10.8, 10.11 | Done (multi-line composer open) | Matches design |
| 7 | Result menu, swipe reply, pins | 10.1, 10.2 | Done | Reply never reruns a command |
| 8 | Catalog + keyword search | 10.6 | Done | Works offline |
| 9 | Risk checker | 6.7 | Done | risk_cases.json passes, then extend |
| 10 | Full screen, long jobs, signal 9 help | 4.4, 6.3, 6.4 | Done (`52527a8`; on-device check pending) | 8.5 tests pass |
| 11 | Bin, search, attach, storage | 10.9, 10.11, 11 | Done (Room/FTS4 + migration in `52527a8`) | Restore works |
| 12 | Smart match proxy (opt-in) | 10.7 | Open (needs API key / eval) | Beats keyword search on 100 requests, else drop |
| 13 | Signing, verification, release | 4, 12 | Open (human-owned: keystore, licence, dev verification, spending, testers) | Signed beta APK |
