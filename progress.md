# Progress Notes

*Session-to-session handoff. Prune hard; this is not a diary.*

## Current status

- Günlük on `main`, sideloaded on the A23 (`:app:installDebug`, `com.burha.fundhelper`). Do **not** uninstall.
- `main` is on AGP 9.5.3 / Gradle 9.6.0 with instrumented tests (`:app:connectedInstrumentedAndroidTest`, 3 tests, install only `com.burha.fundhelper.test`). No local AVD at the moment (SDK `D:/and-sdk`); use the on-demand CI run. A23 smoke check on the AGP 9 build is still pending.
- CI: `ci.yml` runs unit tests on every PR. Emulator tests (`instrumented.yml`, API 34) run only on demand: `run-instrumented` PR label or Actions → Run workflow. First run passed in ~5 min.
- Issue #49: detail lists **1 gün** (from the last two priced days) and **Yılbaşından beri** (`getiriyb`). Not yet looked at on the A23.
- Issue #47: search no longer writes to Room; opening or following a result stores that one row and keeps its `fetchedAt`. Rows stored by earlier searches stay on the phone. Not yet looked at on the A23.
- Issue #26 QA passed on device: empty state (**Henüz olay yok.**); airplane refresh → **HATA** with network detail; snackbar + **Yeniden dene** unchanged; **Temizle**; process kill clears the session log.

## Next

- Contingent #27 only if TEFAS/Akamai blocks the phone.
- Play listing (#28) and store/SPK copy (#29) are `postponed` (no Play Console fee for now). #30 stays contingent later.

## Blockers

- Icon-refresh uninstall wiped the old follow list; that copy cannot be recovered.
- Expected later: TEFAS may challenge a mobile user-agent.
