# SwiftPDF Pivot: AdaptiveFlow → On-Device/Cloud PDF Translation App

## Context

This repo is checked out as "SwiftPDF" but the app inside it was originally **AdaptiveFlow**, a
Gemini-powered language-flashcard app (`metadata.json`, applicationId
`com.aistudio.adaptiveflow.zqyhmp`). Buried inside its single ~1,900-line `StudyViewModel.kt` was
a genuinely solid pipeline for handling large PDFs: copy a picked file to a stable cache path,
extract text **page-by-page with per-page failure isolation** (one corrupt page doesn't kill the
import), fall back to sending raw bytes to Gemini's multimodal endpoint for scanned/image PDFs,
dynamically chunk pages before calling the LLM, and recursively subdivide a chunk (pages →
paragraphs) whenever the API rejects it as too large — all wrapped in error-classified
retry/backoff (fatal vs. rate-limit vs. transient).

The goal: pivot this codebase into a dedicated app that translates large numbers of PDF files
using **on-device Gemini Nano (AICore) as the primary engine**, falling back to the existing cloud
Gemini integration when Nano is unavailable, batch-processing many files in the background via
WorkManager, and producing **translated PDF files** (not just plain text) as output.

Decisions already made (do not re-litigate these):
1. **Full pivot** — flashcard/deck/study/tutor features are removed; Room/Retrofit/Compose
   scaffolding is kept and repurposed.
2. **Nano-first, Cloud-fallback** translation backend, gated by an AICore availability check,
   falling back **per-chunk** (not just once) so a mid-document Nano failure degrades gracefully.
3. **WorkManager-backed batch queue** — select many PDFs at once, translate in the background,
   survive process death.
4. **Recreated PDF output** — a new PDF written via iText (already a dependency, since `itextg`
   can both read and write), not just extracted/translated text.

---

## Status: Step 1 done — the rest is future work

### ✅ Step 1 — Extract `core/pdf` + `core/ai` from `StudyViewModel`, with tests (DONE)

New packages under `app/src/main/java/com/example/core/`:

- **`common/DiagnosticLogger.kt`** — moved as-is from `ui/viewmodel/` (already app-agnostic).
- **`pdf/PdfModels.kt`** — `PdfPage`, `ExtractedDocument` (`TextPages` / `ScannedFallback`),
  `PdfExtractionProgress` (`ExtractingPage` / `Done`).
- **`pdf/PdfTextExtractor.kt`** — per-page extraction with per-page try/catch isolation, the
  scanned-PDF fallback (strict `> 100` char threshold, preserved exactly), and a `PdfPageSource`
  seam (`interface` + `ITextPdfPageSource` default impl) so the resilience logic is unit-testable
  without a real PDF library. **Fixed a real bug**: the original `reader.close()` could be skipped
  if an exception escaped past it before the code reached that line; now wrapped in `try/finally`
  so the reader is always released.
- **`pdf/UriCacheFileHelper.kt`** — relocated `copyUriToCacheFile`/`getFileExtension` verbatim.
- **`pdf/PdfRepository.kt`** — facade combining the above two with the same cleanup-in-`finally`
  guarantee the original inline code had.
- **`ai/ApiErrorClassifier.kt`** — the five error classifiers
  (`isFatalApiError`/`isPayloadTooLargeError`/`isRateLimitError`/`isTransientServerError`/
  `getRecommendedRetryDelayMs`/`getHttpErrorBody`), moved verbatim, now with full test coverage
  (previously had zero).
- **`ai/ChunkProcessor.kt`** — `processChunkRecursive<T>`, a generic version of the original
  `processPagesChunkRecursive`: same retry loop, same backoff formulas, same recursive
  page→paragraph subdivision on payload-too-large, same termination condition — but decoupled from
  `ParsedDeck` via caller-supplied `callApi` and `mergeResults`. Also `dynamicChunkSize(pageCount)`,
  extracted from the inline `when` table.

`StudyViewModel.kt` now delegates to all of the above (`callFlashcardParsingApi` is the only
flashcard-specific piece left inline) — behavior is unchanged, same prompts, same UI progress
messages, same `ImportState` semantics.

**Tests** (`app/src/test/java/com/example/core/{pdf,ai}/`, 33 tests, all passing, plain JUnit — no
Robolectric needed): `ApiErrorClassifierTest`, `ChunkProcessorTest` (chunk-size table boundaries,
fatal-abort, transient retry + eventual give-up, payload-too-large subdivision at both the
page-list and paragraph level, termination on an unsplittable paragraph, order-preservation when
chunks complete out of sequence), `PdfTextExtractorTest` (real iText round-trip ordering, per-page
failure isolation, guaranteed-close on total failure, exact boundary behavior at 99/100/101 chars).

**Build config note**: `app/build.gradle.kts` now sets
`testOptions.unitTests.isReturnDefaultValues = true` so plain JUnit tests can call through
`DiagnosticLogger`'s `android.util.Log` calls without needing Robolectric. (Robolectric itself
is currently broken in the dev sandbox used for this work — its Android 36 sandbox needs Java 21,
only Java 17 was available — this pre-dates the pivot and affects the untouched
`ExampleRobolectricTest`/`GreetingScreenshotTest` too. Not fixed as part of this work; fix by
running on a Java 21 JDK, or downgrade the Robolectric-targeted SDK.)

**Verified**: `./gradlew :app:compileDebugKotlin` and `./gradlew :app:testDebugUnitTest` (33/33 new
tests pass); `./gradlew :app:assembleDebug` gets through compile/ksp/dex and only stops at
APK-signing because there's no local `debug.keystore` in the sandbox (pre-existing gap, see
README's "Run Locally" step 5).

---

### ⬜ Step 2 — `TranslationJob`/`TranslationJobPage` entities + WorkManager plumbing (dark-launched)

Not started. Not wired into any UI — build it standalone and validate with its own test before
touching `MainActivity`.

- **Add dependency**: `androidx.work:work-runtime-ktx` (WorkManager — not present in the project
  at all today).
- **New Room entities** (replace `Deck`/`Flashcard`/`ChatLog` in `data/model/Entities.kt`, or add
  alongside during transition):
  ```kotlin
  @Entity data class TranslationJob(
      @PrimaryKey(autoGenerate = true) val id: Long = 0,
      val sourceUri: String, val displayName: String, val sourceLanguage: String, val targetLanguage: String,
      val status: JobStatus, val totalPages: Int = 0, val completedPages: Int = 0,
      val outputFilePath: String? = null, val errorMessage: String? = null, val retryCount: Int = 0,
      val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = System.currentTimeMillis()
  )
  enum class JobStatus { QUEUED, EXTRACTING, TRANSLATING, WRITING, DONE, FAILED, CANCELLED }

  @Entity data class TranslationJobPage(
      @PrimaryKey(autoGenerate = true) val id: Long = 0, val jobId: Long, val pageNumber: Int,
      val sourceText: String, val translatedText: String? = null, val status: PageStatus
  )
  ```
  Per-page rows are the **durable source of truth** for progress — WorkManager's own
  `setProgress`/`Data` channel is transient and lost on process death. UI observes
  `TranslationDao.getJobFlow(id)`/`getPagesFlow(id)` via Room `Flow`, which survives app restart.
- **`TranslationDao`** + **`TranslationJobRepository`** (mirror the existing `StudyRepository`
  pattern — no interface needed at this scale).
- **`TranslationWorker : CoroutineWorker`** — extract → translate → write for one job, updating
  Room at each phase. Two retry layers must not stack multiplicatively:
  - Internal (`ChunkProcessor`'s `maxAttempts=3`) stays scoped to one chunk within a single
    `doWork()`, unchanged from today.
  - WorkManager-level `Result.retry()` reserved for whole-job failures that exhausted internal
    retry; `Result.failure()` immediately for `isFatalApiError` — never let WorkManager retry
    those. Cap via `TranslationJob.retryCount` so a poison-pill job can't loop forever.
  - On any Worker retry, **skip already-`DONE` `TranslationJobPage` rows** rather than
    re-translating from page 1.
- **`BatchTranslationScheduler.enqueueBatch(uris, sourceLanguage, targetLanguage)`** — one
  `TranslationJob` + one `enqueueUniqueWork(jobId.toString(), KEEP, request)` **per file** (not one
  giant worker looping the whole queue) — gives independent per-file cancel/retry and avoids the
  ~10-minute non-expedited execution window a large batch could exceed.
- **Manifest additions required** (none present today): `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC` (Android 14+ FGS type), `POST_NOTIFICATIONS` — long-running jobs
  need expedited work + a foreground-service notification (`setForeground`/`setExpedited`).
- **Validate** with an end-to-end test against a fixture PDF asserting the job reaches `DONE` with
  a valid output file (Robolectric or `androidx.work.testing.WorkManagerTestInitHelper` + in-memory
  Room — note the Robolectric caveat above if running in a similarly constrained sandbox).

---

### ⬜ Step 3 — Adapt `core/ai` to translation-shaped chunking + wire Nano/Cloud providers

Not started.

- **`TranslationProvider` interface**:
  ```kotlin
  interface TranslationProvider {
      val id: String  // "nano" | "cloud"
      suspend fun isAvailable(): Boolean
      suspend fun translateChunk(pages: List<PdfPage>, chunkId: String, sourceLanguage: String, targetLanguage: String,
                                 onProgress: (String) -> Unit): List<TranslatedPage>
  }
  data class TranslatedPage(val pageNumber: Int, val translatedText: String)
  ```
- **Order-preserving reassembly** (the key adaptation vs. the flashcard version, which just
  concatenated an unordered `cards` list): require the LLM response to echo `pageNumber` per
  translated page (explicit `[[PAGE N]]` markers in the prompt, JSON schema
  `{"pages":[{"pageNumber":int,"translatedText":string}]}`), merge into an indexed
  `arrayOfNulls<TranslatedPage>(totalPages)` so subdivision/retry can never silently reorder or
  duplicate a page. `ChunkProcessor.processChunkRecursive<T>` from Step 1 already supports this —
  it just needs `T = List<TranslatedPage>` and a page-number-aware `mergeResults`.
- **`CloudTranslationProvider`** — reuses `GeminiApi.kt`/`RetrofitClient.generateContentWithFallback`
  unchanged; only the prompt (flashcard → translation) changes.
- **`NanoTranslationProvider`** — wraps the AICore/Google AI Edge SDK: `checkStatus()`-equivalent
  availability gate (`UNAVAILABLE`/`DOWNLOADABLE`/`DOWNLOADING`/`AVAILABLE`), default chunk size of
  **1 page** (Nano's context window is much smaller than cloud Gemini's), no internal retry (local
  failures fall back to Cloud immediately). **Research spike needed**: verify the current AICore
  artifact coordinates/API surface before writing this — the SDK is still experimental and churns.
- **`TranslationCoordinator`** — tries Nano per-chunk, catches failures and falls back to
  `ChunkProcessor`/Cloud for *that chunk only*, so a Nano failure partway through a long document
  doesn't abort the whole job.
- **`PdfRecreationWriter`** (new capability in `core/pdf`) — `write(destFile, translatedPages,
  options)` using iText's `Document`/`PdfWriter.getInstance` + `document.newPage()` per source
  page, `try/finally { document.close() }`. **Concrete risk, budget real time for it**: the default
  `BaseFont.HELVETICA`/`CP1252` cannot render CJK/Cyrillic/Arabic — near-certain for a translation
  app's output. Bundle a Unicode TTF (e.g. Noto Sans) under `app/src/main/assets/fonts/`, load via
  `BaseFont.createFont(assetPath, BaseFont.IDENTITY_H, BaseFont.EMBEDDED)`, select per
  target-language script. Write a failing round-trip test for this *before* fixing it.

---

### ⬜ Step 4 — Build new navigation + Library/Translate/Settings UI, additively

Not started.

- Enable the already-present-but-commented `navigation-compose` dependency
  (`gradle/libs.versions.toml:14`, commented at `app/build.gradle.kts:107` as of Step 1) instead of
  the current flat `NavigationTab` enum + `when` in `MainActivity.kt`.
- New screens: `LibraryScreen` (job list + status/progress, replaces Decks tab), `NewJobScreen`
  (`ActivityResultContracts.OpenMultipleDocuments()` for multi-file picking + "add N files to
  queue"), `JobProgressScreen` (per-page progress, Room-backed so correct even after process death;
  "Open/Share translated PDF" via `FileProvider`), `SettingsScreen` (merges the two existing
  dialogs — API key, default source/target language — plus a new "Gemini Nano: Available /
  Downloading / Unavailable" status row backed by `NanoTranslationProvider.isAvailable()`).
- **Settings persistence**: migrate `SharedPreferences("StudyAppPrefs")` to a `SettingsRepository`
  backed by DataStore-Preferences (already declared-but-commented at
  `app/build.gradle.kts:103`/`gradle/libs.versions.toml:36`). Since `AppDatabase` already uses
  `fallbackToDestructiveMigration()`, there's no need to preserve old preference key names either —
  use fresh keys matching the new source/target *translation* language semantics.
- Toggle old UI vs. new UI (e.g. a debug flag switching `MainActivity`'s `setContent {}`) so both
  can be exercised side-by-side for QA before cutover.

---

### ⬜ Step 5 — Cut over `MainActivity`, delete flashcard code

Not started. Depends on Step 4.

- Flip `MainActivity` to always launch the new nav graph.
- Delete `StudyViewModel.kt`, `Deck`/`Flashcard`/`ChatLog` entities + `StudyDao` + `StudyRepository`,
  `ParsedCard`/`ParsedDeck`, the old `ImportState` sealed interface, all flashcard/study/tutor
  composables (`DecksTab`, `StudySessionScreen`, `InteractiveFlashcard`, `AiTutorBottomSheet`,
  `PathTab`, the two old settings dialogs).
- Remove dead dependencies: `firebase-ai`/`firebase-appcheck-recaptcha`/`firebase-bom` + the
  `google-services` plugin block (confirmed zero references anywhere in `app/src/main/java` —
  genuinely dead/aspirational), and `android.speech.tts.TextToSpeech` usage (flashcard-pronunciation
  only, no translation-flow need).
- Rename the misleading `pdfboxAndroid`/`pdfbox-android` Gradle alias
  (`gradle/libs.versions.toml:42,93`) — it actually resolves to `com.itextpdf:itextg`, not PDFBox —
  to something accurate like `itextg` while all call sites are being touched anyway.

---

### ⬜ Step 6 — Polish pass

Not started. Depends on Step 5.

- Font-embedding for non-Latin translated output (see Step 3 risk).
- Foreground-service notification UX for batch jobs.
- On-device-vs-cloud status indicator wiring in Settings (already scaffolded as a Settings row in
  Step 4 — this is the polish of actually reflecting live `NanoTranslationProvider` state).
- Optional onboarding screen explaining the batch-translate flow (repurposing or replacing
  `TutorialTab`).

---

## Testing strategy for remaining steps

Follow the same pattern established in Step 1: plain JUnit where possible (no Android
dependency), `testOptions.unitTests.isReturnDefaultValues = true` covers incidental
`DiagnosticLogger`/`android.util.Log` calls, reserve Robolectric/instrumented tests only for
things that genuinely need a Room/WorkManager/Context runtime (Step 2's Worker tests, in
particular) — and note the Robolectric-needs-Java-21 caveat if working in a similarly constrained
environment.

- **Step 2**: `TranslationWorker` end-to-end reaches `DONE` with a valid output file; resume-skips-
  already-`DONE`-pages on retry; fatal vs. retryable exception maps to `Result.failure()` vs.
  `Result.retry()`.
- **Step 3**: order-preservation test extended to the real `TranslatedPage` type; `PdfRecreationWriter`
  round-trip test (N pages in → N pages out, or documented overflow behavior); non-Latin script
  round-trip test (write failing first, before the font fix, to document the gap).

## Open risks (carried forward, not papered over)

1. Gemini Nano/AICore device availability is narrow and the SDK is experimental/still-shifting —
   Cloud must stay fully first-class, not an afterthought.
2. iText 5's default font can't render non-Latin scripts — needs bundled Unicode font(s) selected
   per target language.
3. WorkManager's non-expedited execution window (~10 min) and Android 14+ foreground-service-type
   requirements are new surface area (notification UX, runtime permission flow) not present in the
   app today.
4. Order-preserving reassembly under recursive subdivision + WorkManager retry is the most
   logic-dense new correctness surface in the pivot.
5. This plan preserves the existing *reactive* (retry-then-subdivide) chunking strategy rather than
   adding proactive token estimation — an intentional known limitation, not a blocker.
6. Robolectric is currently non-functional in at least one dev sandbox used for this work (Java
   17 vs. the SDK 36 sandbox's Java 21 requirement) — confirm the real dev/CI environment doesn't
   have the same issue before relying on Robolectric-based tests for Step 2's Worker tests.
