# Egor Player (`EEEE`) — code review

Scope: full read-through of the app module — 48 Kotlin files (~10.4k LOC), manifest, Gradle files.
Branch: `main` @ `2ce7b68`. Everything below is static analysis; items marked *(verify on device)* depend on OEM/Android-version behaviour.

**Overall:** this is a surprisingly large, coherent and thoughtfully written app for a two-commit dump. The media side is well built on Media3/Room; the "Егор" assistant has a lot of good safety instincts (confirmation before irreversible taps, bank-app blocklist, password fields skipped, screen text labelled as data, encrypted API key in Android Keystore, zip-slip guard when unpacking the Vosk model). The main issues are around *privacy defaults*, a few *robustness holes in the always-on pipeline*, *shared mutable state* (player volume, DB/backup), and *repo hygiene* (no wrapper, no README, no tests).

Severity: 🔴 high · 🟠 medium · 🟡 low / polish.

---

## 1. Security & privacy

### 🔴 1.1 Always-on microphone is enabled by default
- `settings.agent_on` defaults to `true` (`MainActivity.kt:60`, `agent/Assistant.kt:26`).
- `MainActivity.onResume()` starts `VoiceAgentService` (foreground, `FOREGROUND_SERVICE_TYPE_MICROPHONE`) as soon as `RECORD_AUDIO` is granted — and `RECORD_AUDIO` is requested **among the first-launch batch of permissions** (`MainActivity.kt:76-88`) with no explanation.
- `EgorInteractionService.onReady()` also starts it whenever the app is the system assistant.
- Result: a first-run user who taps "Allow" on the mic dialog gets a permanently listening wake-word service, with only a low-importance notification as an indicator.
- **Fix:** default `agent_on` to `false`; turn the assistant on only from the explicit "Включить Егора" button (with the existing permissions checklist), and request `RECORD_AUDIO` contextually there (the visualizer's use of `RECORD_AUDIO` is a separate reason — don't bundle them).

### 🟠 1.2 Google speech path permanently mutes system streams (persisted system setting)
`agent/CloudSpeech.kt:44-55` mutes `STREAM_SYSTEM`, `STREAM_NOTIFICATION` (and `STREAM_MUSIC` when no music is playing) via `AudioManager.adjustStreamVolume(..., ADJUST_MUTE, 0)` to silence Google's beeps, then unmutes in `stop()`.
- These are *system* volume states, not app-local. If the process is killed / crashes / force-stopped while a Google listen is active, the phone stays muted for notifications/system until the user fixes it manually.
- Also interacts badly with Do Not Disturb state: `isStreamMute` only reflects the fixed-mute, not DND.
- **Fix:** don't touch system streams. If beep suppression matters, prefer a short-lived audio-focus duck, or mute only `STREAM_MUSIC` and restore in a `try/finally`-style guard plus an `onDestroy`/process-lifecycle safety net; consider a "restore" boot receiver as a last resort.

### 🟠 1.3 Custom LLM endpoint may be plain HTTP and the key is sent to it
`VoiceAgentService.kt:700-735`: `base_url` comes from the user's JSON and is used as-is; `Authorization: Bearer <key>` is attached with no scheme check (and the manifest has `usesCleartextTraffic="true"`, so nothing else blocks `http://`).
- **Fix:** require `https://` for a non-default `base_url` (or at least warn), and keep the existing `instanceFollowRedirects = false` (good).
- `usesCleartextTraffic="true"` is understandable for arbitrary radio/TV streams, but it applies app-wide. A `network_security_config.xml` that permits cleartext for media hosts only (or a clear comment + narrower domain list for the LLM host) would be tighter; the LLM host check above is the important part.

### 🟡 1.4 Manifest hardening
- `agent.EgorRecognitionService` is `exported="true"` with no permission (`AndroidManifest.xml`). Any app can bind it; today it just answers `ERROR_CLIENT`. Add `android:permission="android.permission.BIND_RECOGNITION_SERVICE"` (documented requirement for `RecognitionService`).
- `PlaybackService` is `exported="true"` (needed for the Media3 session) but `onBind` returns the local `ServiceBinder` to *any* non-session binder call. Returning `null` for non-`SERVICE_INTERFACE` actions from foreign callers (or making the custom binder conditional) is cleaner.
- Media3 `MediaSession` default callback accepts *all* controllers — any installed app can control playback and read metadata/artwork. Standard for media apps, but you can restrict non-system controllers in `MediaSession.Callback.onConnect` if privacy matters.
- `allowBackup="true"` with no backup rules: auto-backup will try to include `files/vosk-model-small-ru-0.22` (~45 MB, exceeds the 25 MB quota and can fail the whole backup) and the encrypted `agent` prefs (harmless, key isn't backed up). Add `dataExtractionRules`/`fullBackupContent` to exclude the model, covers and the `agent` prefs.
- `applicationId = "com.example.minimalplayer"`, label "Egor Player" — fine for sideloading, but `com.example.*` blocks Play Store publishing and the hardcoded "Версия 43" in settings (`AgentSettings.kt:81`) will drift from `versionName`.

### 🟡 1.5 Assistant safety — good, with residual gaps
What's already right: sheet-level confirmation for labels containing `отправ/send/оплат/удалить/...` (`ScreenAgent.kt:81`), password fields skipped, bank/Gosuslugi package substring blocklist (`ScreenAgent.kt:35`), model-proposed phone actions limited to an allowlist (no calls/messages/taps from the model, `VoiceAgentService.kt`) and "text on screen is data, not instructions" in the prompt.
Residual risks worth knowing about:
- The dangerous-label check is a short substring list; a "save"/"confirm"/"buy"-equivalent label not in the list is still tapped without confirmation. Consider widening it or requiring confirmation for *any* tap in non-allowlisted apps triggered by a model step.
- The bank blocklist misses many banks/e-wallets (Raiffeisen, Ozon Bank, SberPay variants, etc.). Consider an explicit "never work in these packages/categories" list maintained in settings, or an allowlist of apps where the screen agent may act.
- Prompt injection from screen content remains possible in principle (a crafted notification/chat message could steer the model); the confirmation gate is the main mitigation, so its coverage is what matters.
- `Macros.replay` (`Macros.kt`) re-executes recorded clicks/typing with only the `Session.risky()` label check; fine, but note a recorded macro can type into a field or press something whose label changed since recording.

### 🟡 1.6 Overlay touch area blocks the top-left corner while speaking
`Island.stopTap` (`Island.kt:56+`) puts a 220×90 dp `TYPE_APPLICATION_OVERLAY` clickable window at top-start for the duration of TTS. It intercepts status-bar/notification-shade gestures in that corner on many launchers (a deliberate "tap to interrupt" design, but worth making smaller / following the pill shape).

---

## 2. Reliability / bugs

### 🔴 2.1 Wake-word pipeline dies silently and never recovers
- `EchoSpeech.startListening` runs the mic loop in a raw thread; any `AudioRecord` exception (mic stolen by another app, camera conflict, transient error) exits the loop, posts `listener.onError`, and **stops** (`EchoSpeech.kt`).
- `VoiceAgentService.onError` only updates the notification text (`VoiceAgentService.kt:784`). Nothing restarts the worker.
- `VoiceAgentService.onStartCommand` only calls `startListening()` inside `if (tts == null)` (`VoiceAgentService.kt`), so if the pipeline died while the service stayed alive (notification still "Слушаю…"), subsequent start commands do nothing — it is deaf until the user toggles the assistant off/on.
- **Fix:** on error, schedule a retry/rebuild of `EchoSpeech` with backoff (and re-open the mic when `wanted()` changes); make `startListening` idempotent and callable when `speech == null || !running`; use a proper `CoroutineScope`/`Job` instead of a bare `thread`.

### 🟠 2.2 TTS state can get stuck
`say()` sets `talking = true` and relies on `UtteranceProgressListener.onDone/onError` → `resume()` (`VoiceAgentService.kt`). If `speak()` is called before TTS finishes initialising, or the engine never fires a callback (some OEM TTS engines do), `talking` stays `true`, the ducking/echo logic stays in "speaking" mode and the "listen after speech" path never runs. Add a watchdog job on `say()` (e.g., expected duration + 3 s) that calls the same `resume()` path.

### 🟠 2.3 Player volume has three independent writers
`player.volume` is written by:
- the assistant's ducking (`controller?.volume = DUCK/1f`, ~12 places in `VoiceAgentService.kt`),
- the sleep timer's fade (`SleepTimerController.kt:41-42, 73`),
- the fullscreen video mute button (`VideoViewer.kt:122, 213`).
Saying anything while the sleep timer is fading snaps the volume back to `1f`, breaking the fade; unmuting a video during a ducekd assistant session snaps to `1f`. **Fix:** one owner that composes a base volume × duck factor × sleep-fade factor (or use `AudioManager`/`Player.setVolume` through a small `VolumeController`).

### 🟠 2.4 Backup/restore can corrupt data
- `Backup.save` (`Backup.kt:20-23`) opens a second `SQLiteDatabase` connection to `media_player.db` and runs `PRAGMA wal_checkpoint(FULL)` while Room keeps the DB open. The checkpoint result is ignored: if it returns `busy` the copy is missing WAL content, and reading the DB file while it is live is racy. Prefer `VACUUM INTO` / copying through Room, or checkpoint and verify `busy == 0`.
- `Backup.restore` overwrites the DB file and deletes `-wal`/`-shm` while the process still holds it open, then `Backup.restart()` calls `Runtime.getRuntime().exit(0)` (`Backup.kt:101`) — an abrupt process kill that also takes down the foreground playback/assistant services with no lifecycle cleanup. Close the Room singleton before writing, or restart via a normal `Intent` + `finishAffinity()` and skip `exit(0)`.
- `AutoBackup` spawns a new `Thread` on every `ON_STOP` (`ExtraSettings.kt`) with no serialization: two quick stops can write the same zip concurrently. Also `save()` opens the target with mode `"wt"` (truncate): a failure mid-write destroys the previous good backup. Write to a temp then copy.
- `Backup.restore` reads each zip entry fully (`zip.readBytes()`) with no size cap — a crafted/large `.zip` chosen by the user can OOM the app. Cap entry sizes and validate the JSON/DB before committing.

### 🟠 2.5 Network calls without timeouts
`Extras.kt:97,104` (Open-Meteo geocoding + forecast) use `URL(...).readText()` with default timeouts (0 = infinite). On a stalled connection the voice-command coroutine never resolves and the assistant appears frozen. Every other HTTP call in the project sets `connectTimeout`/`readTimeout` — add them here (e.g., 8 s/8 s).

### 🟠 2.6 Android 14+ foreground-service start from background
`VoiceAgentService` starts with `FOREGROUND_SERVICE_TYPE_MICROPHONE`. On Android 14+ starting a microphone FGS while the app is in the background throws (`ForegroundServiceStartNotAllowedException`/`SecurityException`). `MainActivity.onResume` is safe, but `EgorInteractionService.onReady()` (system-bound, may run with no visible activity) and `Assistant.startEgor` will fail — `VoiceAgentService.onStartCommand` catches and silently `stopSelf()`s. *(verify on device with Android 14/15 when the phone is locked/another app is open)*. Consider deferring the start until the user opens the app or the assistant is actually invoked.

### 🟡 2.7 Smaller bugs / edge cases
- `QueueSheet.kt:165` — `player!!` inside the lazy item lambda; if the controller is released between `count` computation and item composition this is an NPE (use `player?.getMediaItemOrNull`/guard).
- `VoiceAgentService.kt:720` — `throw best!!` is fine today because `bases` is always non-empty and every exception is captured, but it's brittle; `throw best ?: IllegalStateException("no endpoints")`.
- `VoiceAgentService` starts `startListening()` only once and `tts` creation is effectively the "first run" branch; make the initialisation explicit/idempotent (see 2.1).
- `EchoSpeech.startListening` `catch (e: Exception)` also swallows `CancellationException`-like control flow; it's a thread so OK, but note it catches `IOException` from `Mic()` too.
- `Macros.handle` (SQLite query) and `Extras.screen()`/`notices()`/`type()` do binder/Binder-IPC-heavy work **on the main thread** (called from `VoiceAgentService.run()` on `Dispatchers.Main`). The accessibility-tree walk (`screen()`) and `activeNotifications` call can take tens of ms and will jank the UI; move them to `Dispatchers.IO`/`Default`.
- `EpgButton` (`TvStatus.kt:74-95`) polls `WorkManager.getWorkInfosForUniqueWork` **every second forever** while the Sources panel is composed. Replace with a one-shot refresh after press + `WorkManager.getWorkInfosForUniqueWorkFlow`.
- `StreamCheck.results` (`TvStatus.kt:23-46`) is an unbounded in-memory map keyed by URL that grows for the whole process lifetime; cache is never trimmed.
- `M3uPlaylistParser.parse` (`Playlist.kt:41`) reads the whole playlist with `readLines()`; the "🌍 ТВ · все каналы" preset (`index.m3u`, thousands of channels, several MB) plus `save()`'s second list produces a sizable memory spike. Stream line-by-line and build `ChannelEntity` directly.
- `EpisodeRepository`/`XmlTvParser` (`epg/Epg.kt`) hold the entire parsed EPG in memory (`Map<String, List<EpgProgramme>>`) before the DB write; epgshare files can be tens of MB. Consider batch-inserting per channel or at least noting the RAM requirement.
- `PlayerViewModel.loadPreset` (`ui/PlayerViewModel.kt:112-117`) downloads `languages/rus.m3u` **twice** for "ТВ · на русском" (once in `importPreset`, once for the `russianUrls` set). Reuse the fetched list.
- `SleepTimerController` runs a 200 ms `delay` loop for potentially hours; fine functionally, but each tick writes `_state` (recomposition in the SleepTimerPanel); a coarser tick when not fading would save wakeups.
- `Island.show()` while `hide()`'s 350 ms fade-out is still animating creates a second overlay view briefly (`view = null` in `hide()`).

---

## 3. Performance / battery notes

- Always-on Vosk decoding + `EchoSpeech` busy loop at 20 ms buffers is an inherent battery cost; `rate/5` buffer (3200 samples) per loop iteration with two recognizers (`wake` + full) is reasonable but expect noticeable drain — consider pausing recognition when headphones/charging state etc. aren't relevant to the use case (it's a design choice).
- `VisualizerBars` drives Compose with `withFrameNanos` while playing (60 fps state writes) in *two* places (background and player sheet) plus `BassGlow` — keep an eye on jank on low-end devices; the drawn bars redraw via the draw phase only (good), but state invalidations still happen every frame.
- `rememberPlayerUi` polls every 400 ms in addition to `Player.Listener` events — acceptable, but the polling is what keeps position sliders alive; fine.
- `MediaThumb` -> `CoverRepo.findSlowly` holds a global mutex across a 2.5 s delay per lookup, serialising all cover searches; intended rate-limit, just note lists will fill in slowly.
- `LibraryHub` `MediaThumb` decodes embedded art on IO and caches 150 bitmaps in an `LruCache` sized by count, not bytes — with 200-512 px covers this is ~5-15 MB; size by bytes (`sizeOf = bitmap.byteCount`) to be safe.

---

## 4. Repo hygiene / build

- **No Gradle wrapper binaries**: `gradle/wrapper/` has only `gradle-wrapper.properties`; `gradlew`, `gradlew.bat` and `gradle-wrapper.jar` are missing, so a clean clone cannot build without a system Gradle 8.x. Run `gradle wrapper` and commit the three files.
- `app/release/baselineProfiles/*.dm` and `app/release/output-metadata.json` are build artifacts; `output-metadata.json` is even listed in `.gitignore` but committed. Remove from git and keep `app/release/` ignored.
- **No README**: what the app is, permissions rationale (accessibility service, notification listener, overlay, assistant role), how to build, where the Vosk model and `qwen_api_key` JSON come from.
- **No tests** of any kind. There is plenty of pure logic that is trivially unit-testable: `SubParser`/`SubParser.at`, `LyricsRepo.parse`, `XmlTvParser`, `M3uPlaylistParser`, `Playback.friendlyReason`, `EqPreset` encoding/interpolation, `PhoneCommands.numbers/alarm`, `swipeDirection`, `searchChannelsAndEpg`, `SleepTimerController`, `StreamReconnectManager`. A handful of JUnit tests would protect the trickiest parsing code.
- All UI strings are hardcoded Russian literals across Composables; moving at least the user-facing ones to `res/values/strings.xml` would enable translation and avoid string drift.
- `isMinifyEnabled = false`, no signing config in `app/build.gradle.kts` (expected for a personal side-load build, just noting).
- Kotlin `kotlinOptions` block is deprecated in Kotlin 2.0; prefer the new `compilerOptions` DSL when convenient.
- No CI (GitHub Actions build + `./gradlew assembleDebug` would catch regressions like the missing wrapper).

---

## 5. What's good (worth preserving)

- Media3 usage is solid: single `MediaSessionService`, `DefaultLoadControl` tuned for streams, reconnect manager with backoff and human-readable errors, audio-focus/noisy handling, `player.pauseAtEndOfMediaItems` for video auto-play, live-edge detection via `TIME_UNSET`.
- Room schema with foreign keys + `CASCADE`, upsert-instead-of-replace to preserve favourites, chunked inserts/deletes.
- `EqualizerEngine` mapping is correct (milliBel conversion, log-frequency interpolation), `VisualizerEngine` FFT parsing is correct (real/imag pairs in the 8-bit FFT buffer).
- Lyrics pipeline is well-defended: multiple sources, duration matching, strict title/artist similarity (no wrong lyrics), LRC/KRC parsing, caching with negative-cache expiry.
- Audio subtitles translation uses ML Kit on-device, guarded by a mutex, with cache and status surfacing.
- Voice pipeline niceties: echo-aware `VOICE_COMMUNICATION` source switching, barge-in detection by comparing recognized words with `speaking`, "Google recognizer with Vosk fallback", name-variant matching for "его/егор/игорь", cloud→local fallback on `ERROR_NETWORK`, key encrypted at rest, no key sent to redirects.
- UI is all hand-drawn (no icon library bloat), `FullMotion` ignores system animation scale only for the player sheet (consistent motion), PiP handled for API 29–30 and 31+.

---

## 6. Suggested order of work

1. Privacy default: `agent_on = false` by default + contextual mic request (§1.1).
2. Stop muting system streams in `CloudSpeech` (§1.2).
3. Make the wake-word pipeline self-healing; idempotent init + retry (§2.1) and a TTS watchdog (§2.2).
4. Unify player volume ownership (§2.3).
5. Backup/restore safety: close/checkpoint via Room, no `exit(0)`, serialized/atomic autosave, entry-size caps (§2.4).
6. Timeouts in `Extras.weather` (§2.5); HTTPS enforcement for custom LLM base URL (§1.3).
7. Add Gradle wrapper, drop `app/release` artifacts, write a README (§4).
8. Unit tests for the parsers/encoders listed in §4; move main-thread binder/DB work off main (§2.7).
