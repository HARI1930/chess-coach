# Chess Coach: assistive, voice-guided chess trainer for Android

Chess Coach reads a chessboard from your screen during puzzles and games against bots. It says each move aloud, explains in plain English why a move is strong or weak, offers step-by-step hints, and shows a review dashboard after the game. It is built for blind and low-vision players, neurodivergent learners, and anyone training on their own.

- Standard Android APIs only: MediaProjection (with a foreground service and a visible notification), ImageReader, TextToSpeech, and a `SYSTEM_ALERT_WINDOW` overlay card.
- Runs entirely on the phone. Board reading is plain on-device pixel analysis, and positions are analysed by Stockfish over UCI, or by a small built-in engine when Stockfish isn't available.
- Every position is strictly validated as FEN before it reaches the engine.

## Fair play

| Mode | Live analysis and hints | Use it for |
|---|---|---|
| **Narrate only** (default) | No. Moves are read aloud; analysis waits until the game ends | Any game, including rated games |
| **Puzzle training** | Yes | Puzzles, studies, positions you set up |
| **Practice vs bot** | Yes | Games against computer opponents |

Chess.com, Lichess and other sites ban engine help in games against people. Keep the hint modes for puzzles, bots and analysis.

---

## Phase 1: architecture

### Data flow

```
 Screen ─▶ MediaProjection ─▶ ImageReader (RGBA, half res, ≤2.5 fps, drops frames while busy)
                                   │
                                   ▼  RgbFrame (ARGB IntArray)
 ┌─────────────────────────── core (pure Kotlin, unit-tested) ───────────────────────────┐
 │ vision/   BoardLocator   finds the 8×8 checker pattern (corner sampling, coarse→fine)  │
 │           Calibrator     learns piece templates from the start position, or reuses    │
 │                          saved templates on a puzzle board (orientation auto-detect)  │
 │           BoardRecognizer  per-square foreground mask → empty / colour / piece type   │
 │                                   │  Array<Piece?>[64]                                │
 │ pipeline/ stability filter (same grid N frames in a row; ignores animations)          │
 │                                   ▼                                                   │
 │ tracking/ GameTracker   finds the 1 or 2 legal moves that explain the change;          │
 │                         otherwise rebuilds the position and validates it as FEN       │
 │                                   ▼  PlyRecord(before, move, SAN, after)              │
 │ chess/    Fen.validate  strict: charset, 6 fields, ranks, kings, pawns, castling,      │
 │                         en passant, counters, check legality                          │
 │                                   ▼  canonical FEN only                               │
 │ engine/   UciEngine (Stockfish process) │ MockEngine (offline alpha-beta)             │
 │                                   ▼  EngineResult(bestMove, Evaluation, PV)           │
 │ explain/  MoveExplainer  quality (best … blunder) + patterns: free capture, fork,      │
 │                          threat, check/mate, castling, development, hanging pieces,   │
 │                          allows/misses mate → plain-English sentences, hint ladder    │
 │                                   ▼  CoachEvent                                       │
 │ review/   ReviewBuilder  accuracy, mistake counts, eval graph, key moments, lessons    │
 └───────────────────────────────────────────────────────────────────────────────────────┘
                                   │
                ┌──────────────────┼────────────────────┐
                ▼                  ▼                    ▼
           Speaker (TTS)     HudOverlay (card)    ReviewActivity (dashboard)
```

### File tree

```
.github/workflows/build-apk.yml     CI: unit tests + debug APK on every push
scripts/fetch-stockfish.sh          downloads Stockfish Android ARMv8 into jniLibs
core/                               pure Kotlin/JVM library (no Android dependencies)
  src/main/kotlin/com/assistivechess/core/
    chess/     Types.kt  Position.kt (legal move generation)  Fen.kt (strict validator)  Notation.kt (SAN + spoken)
    engine/    Engine.kt (Evaluation, interfaces)  UciEngine.kt (UCI process + parser)  MockEngine.kt
    explain/   MoveExplainer.kt
    tracking/  GameTracker.kt
    vision/    Vision.kt (locator, calibrator, recogniser, template codec)
    sim/       MockBoardSimulator.kt (synthetic screenshots + scripted game)
    review/    GameReview.kt
    pipeline/  CoachPipeline.kt (modes, settings, events)
  src/test/kotlin/…   FenValidatorTest  MoveExplainerTest  ChessRulesTest (perft)  PipelineSimulatorTest
app/                                Android shell
  src/main/AndroidManifest.xml
  src/main/java/com/assistivechess/app/
    CoachSession.kt          app state, worker thread, engine choice, calibration storage
    ScreenCaptureService.kt  MediaProjection foreground service (Android 14+ compliant)
    HudOverlay.kt            floating card: Hint / Repeat / Board / Calib. / Stop
    Speaker.kt               TextToSpeech wrapper
    MainActivity.kt          mode, speech, permissions, start/stop, offline demo
    ReviewActivity.kt        post-game dashboard + evaluation graph
  src/main/jniLibs/arm64-v8a/libstockfish.so   (added by CI, not committed)
```

### Design choices

- **Testability.** All chess, vision and coaching logic lives in `:core`, which has no Android dependencies, so it is unit-tested on the JVM. The `:app` module only connects Android APIs to it.
- **Offline simulator.** `MockBoardSimulator` draws synthetic phone screenshots, with app chrome, last-move highlights and either orientation. The tests and the app's **Run offline demo** button send these through the real pipeline, vision included.
- **Running Stockfish on Android.** Android 10+ doesn't let apps run files from their data folder. Stockfish is therefore packaged as `lib/arm64-v8a/libstockfish.so` with `useLegacyPackaging = true`, which installs it in the native library folder, where running it is allowed.
- **Engine input safety.** The UCI layer only sends `position.toFen()` from a `Position` that passed `Fen.validate`. It also refuses any command containing control characters, so text from the screen can't inject UCI commands.
- **Accessibility.** Text is large and high-contrast, touch targets are at least 48 dp, and headings and buttons are labelled for TalkBack. Hints come in steps: the first names the piece, the second gives the move and why. **Board** reads out every piece, and you can choose brief or detailed explanations and the speech speed.

---

## Build it from your phone (no PC)

1. Create a new GitHub repository and upload these files, keeping the folder structure. GitHub's web uploader handles folders best on a computer. From a phone, the easiest route is **Termux**: `pkg install git gh unzip`, unzip the project, then `git init && git add . && git commit -m init && gh repo create --source . --push`.
2. Each push starts **Actions → Build debug APK**. When the run is green, open it and download **chess-coach-debug-apk** under *Artifacts*. It's a zip containing `app-debug.apk`.
3. Install the APK (allow "install unknown apps" for your browser or file manager).
4. Open **Chess Coach**:
   - Tap **Allow floating coach card** and enable it.
   - Tap **Run offline demo** to hear the whole pipeline on a scripted game, with no screen capture needed.
   - Choose a mode, tap **Start screen coaching**, accept the screen-capture prompt, then switch to your chess app.
5. **Calibration.** The first time, show a new game at the starting position. The coach learns how that app draws its pieces and saves the templates. After that it can also read puzzle boards that start mid-game. Tap **Calib.** on the card if you switch apps or board themes.

Keep the floating card off the board, because it is part of the captured screen. You can drag it by its title.

## Limits

- Board reading is template-based. It works best on flat 2D piece sets with the board fully visible and not covered by arrows or pop-ups. 3D boards, heavily stylised pieces, or a board that changes size mid-game need recalibration or may not be read. The coach only accepts board changes that are legal moves, so misreads are ignored rather than announced as moves.
- Stockfish is bundled for 64-bit ARM phones, which is nearly all phones from the last few years. Other devices use the built-in engine, which is much weaker.
- The explanation patterns (forks, hanging pieces, threats, and so on) are deliberately simple and deterministic. The move quality labels come from the engine's evaluation.

## License

Stockfish is licensed under GPLv3. If you distribute an APK that bundles it, release this project under GPLv3 too. The easiest way is GitHub's **Add file → Create new file → `LICENSE` → Choose a license template → GNU GPLv3**.
