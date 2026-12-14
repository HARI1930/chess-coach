# Chess Coach: assistive, voice-guided chess trainer for Android

Chess Coach reads a chessboard from your screen during puzzles and games against bots. It says each move aloud, explains in plain English why a move is strong or weak, offers step-by-step hints, and shows a review dashboard after the game. It is built for blind and low-vision players, neurodivergent learners, and anyone training on their own.

- Standard Android APIs only: MediaProjection (with a foreground service and a visible notification), ImageReader, TextToSpeech, and a `SYSTEM_ALERT_WINDOW` overlay card.
- Runs entirely on the phone. Board reading is plain on-device pixel analysis, and positions are analysed by Stockfish over UCI, or by a small built-in engine when Stockfish isn't available.
- Every position is strictly validated as FEN before it reaches the engine.

## What's new in 0.4

- **Reads any position, with no starting position needed.** Pieces are named from general outline rules: pawns are shortest, rooks have a flat top, knights are lopsided, queens have a crown, and each side's largest piece is its king. The result is then checked against the rules of chess. Verified on a real Chess.com screenshot (flipped board, coordinate labels, last-move highlights, end-of-game badges): exact position at every capture size from 0.35× to 1×.
- **Labels and badges ignored.** Only the largest connected shape in each square counts as the piece.
- **Self-correcting.** When a new game starts, the exact piece shapes are re-learned from the starting position.
- **Best move and Scan work straight away on a game in progress.** They read the board on the spot if the coach hasn't yet.

## What's new in 0.3

- **★ Best move button.** It reads the live board right now, even if the coach missed earlier moves, runs a deeper Stockfish search, and says the strongest move, why it works, the expected reply and the evaluation. It works in Puzzles and Bot games.
- **⟳ Scan button.** It re-reads the board now and tells you whose move it is.
- **Works without the floating card.** Best move, Scan and Stop are buttons in the notification, which also shows the latest message. There's also a **Best move** Quick Settings tile.
- **Help for a blocked card permission.** Shown on the home screen: App info → ⋮ → Allow restricted settings. Xiaomi and Samsung variants are covered too.
- **Stockfish always bundled.** If the release download fails, the build compiles Stockfish from source with the Android NDK.

## What's new in 0.2

- **New board reader.** It fills in each piece's outline, so white pieces on light squares are no longer misread as black. It also scores every legal move against what it sees instead of trusting each square, so one unclear square can't block move detection. Tested on full-width boards with coordinate labels, last-move highlights, shaded pieces, scaling blur and noise, across 4 colour themes and both orientations, over a 20-move game with captures and castling on both sides.
- **Learns as you play.** Each confirmed move teaches it how your app draws that piece. New games are detected automatically.
- **Live mini-board** on the floating card shows exactly what the coach reads.
- **What the coach sees** screen: the captured screen with the detected board outlined, the position it reads, and a status checklist. Snapshots save to Pictures/ChessCoach so you can share them.
- **Mark the board by hand**: tap two corners if automatic finding fails.
- **Speaks only when something changes.** No more repeated messages.
- **Vibration patterns**: a tick for your move, a double tap for "your turn", a long buzz for a mistake.
- **Full-screen capture on Android 14+**, so the coach keeps seeing the board when you switch apps.
- **New dark, high-contrast design** with a setup checklist.

## Troubleshooting

| What happens | What to do |
|---|---|
| "Board seen: show the starting position once" | Start a new game in your chess app. It's needed once per piece style. |
| The mini-board doesn't match your app | Tap **Find** on the card. If it still doesn't match, open **What the coach sees → Mark the board by hand**. |
| Nothing happens at all | Open **What the coach sees**. If no screen was captured, start coaching again and choose **Entire screen**. |
| Floating card permission is blocked or greyed out | Settings → Apps → Chess Coach → ⋮ (top right) → **Allow restricted settings**, then allow "Display over other apps". On Xiaomi: Other permissions → Display pop-up windows. You can also skip the card and use the notification buttons or the Quick Settings tile. |
| Best move seems weak | Home screen checklist: "Stockfish engine installed" must be green. If it isn't, check the **Add Stockfish** step in the Actions log. |
| Still stuck | **What the coach sees → Save snapshot**, then share the image from Pictures/ChessCoach. |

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
 │                                   │  per-square likelihoods (empty / 12 piece kinds)  │
 │ tracking/ GameTracker   scores "no change", every legal move and move+reply against    │
 │                         the evidence; best fit must win by a margin. Otherwise it      │
 │                         repairs the reading to the most likely legal position (FEN)   │
 │ pipeline/ same decision on N frames in a row (ignores animations), learns templates    │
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
    sim/       MockBoardSimulator.kt (simple synthetic screenshots)  RealisticRenderer.kt (harsh phone-like screenshots)
    review/    GameReview.kt
    pipeline/  CoachPipeline.kt (modes, settings, events)
  src/test/kotlin/…   FenValidatorTest  MoveExplainerTest  ChessRulesTest (perft)  PipelineSimulatorTest  RealisticVisionTest
app/                                Android shell
  src/main/AndroidManifest.xml
  src/main/java/com/assistivechess/app/
    CoachSession.kt          app state, worker thread, engine choice, calibration storage
    ScreenCaptureService.kt  MediaProjection foreground service (Android 14+ compliant)
    HudOverlay.kt            floating card: Hint / Repeat / Board / Calib. / Stop
    Speaker.kt               TextToSpeech wrapper
    MainActivity.kt          home: status, setup checklist, mode, voice, tools
    DiagnosticsActivity.kt   "What the coach sees": capture, board outline, read position, fixes
    ReviewActivity.kt        post-game dashboard + evaluation graph
    Widgets.kt               mini-board, board marker overlay, haptics, palette
    UiKit.kt                 shared dark, high-contrast view styling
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
