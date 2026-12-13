# Burmese keyboard for Android

Build one Android app that lets someone type or dictate Burmese in an ordinary text field, then open the same app to record and translate a voice note. Use MBoard as the reference for typing behavior and MSpeech as the reference for recording. Compare observable results on Android with those references before claiming feature parity. [Shared product discussion](https://chatgpt.com/s/cx_6b1c463d01748191b320de857df87e26) · [MBoard](https://github.com/eimg/mboard) · [MSpeech](https://github.com/eimg/mspeech)

**First milestone:** On a physical Android phone in airplane mode, enable the keyboard, type `မြန်မာ` in another app, dictate one Burmese phrase, and edit the result. Moving the caret during recognition must leave the transcript available for manual insertion.

## Starting point

The workspace contains a native Kotlin keyboard, setup activity, Burmese composition tests, bilingual emoji search, suggestions, and the checksum-verified Freococo speech model. Keyboard drafts can be translated offline from Burmese to English after a separate 424 MB download in setup. Voice notes, learned suggestions, and additional translation languages are later work.

On a fresh checkout, run `python scripts/prepare-model.py` before building. Install SDK 36, NDK 28.2.13676358, and CMake 3.22.1 from the Android SDK Manager. With the SDK and JDK configured, run `gradlew.bat :app:assembleDebug :app:testDebugUnitTest` on Windows. The first native build downloads the pinned SentencePiece sources. The APK is built under `app/build/outputs/apk/debug/`.

The composition test replays 458 upstream tap sequences. The Android instrumentation test feeds a 16 kHz mono PCM conversion of Freococo’s example clip into the same recognizer used by the keyboard. Physical-device microphone capture and cursor-change behavior still need live verification. [Reference audio](https://huggingface.co/freococo/myanmar_asr/blob/e40d48e354f6ee1b8e15e4fc513cfba7d624e80a/example.mp3)

Proposed defaults are native Kotlin, Android 8.0 or later, and “Pyin Keyboard” as a working name. The reference snapshot for layouts, fixtures and bundled data is MBoard commit `9b5745e8f91a2c7ffde28f2b8ce892c7a022c773`. [Pinned source](https://github.com/eimg/mboard/tree/9b5745e8f91a2c7ffde28f2b8ce892c7a022c773)

## App structure

| Part | Responsibility |
| --- | --- |
| System keyboard | A Kotlin `InputMethodService` renders the keys. An editor adapter uses `InputConnection` to compose, commit, delete, move the caret, and honor the host field’s Enter action. |
| Setup and recorder | One launcher activity provides enable/select controls, a practice field and microphone permission. Later stages add preferences, voice-note history and translation downloads. |
| Shared engines | A pure Kotlin Burmese composer can run against fixtures on the JVM. Both Android entry points use the same speech engine, vocabulary and model files. The translation engine is loaded on demand. |
| Local data | Store preferences, user-defined shortcuts and saved notes in app-private storage. Keep audio in memory for active recognition. Keep typed text, audio and transcripts out of diagnostics. |

The user enables the IME through Android Settings and selects it through the system picker. Microphone access is requested when the user chooses dictation or recording. [Android input method guide](https://developer.android.com/develop/ui/views/touch-and-input/creating-input-method)

## Build sequence

### 1. System keyboard and Burmese composition

- Deliver the setup screen and practice field, followed by Burmese and English layouts, Shift, symbols, digits, punctuation, language switching, space, backspace and editor actions.
- Port the Burmese composition rules for pre-base ေ, medial ordering, stacked consonants, kinzi and multi-character keys. Keep the active syllable in the host’s composing span. End ownership on selection changes and editor switches.
- Replay the upstream tap-sequence fixtures and compare exact Unicode code points. For example, tapping `ေ` then `က` produces `ကေ`, and backspace leaves `က`. Also test replacing a selection and editing in the middle of an existing word.

**Exit check.** Install a debug APK, enable it through Settings, and type and edit Burmese and English in the practice field and an unrelated Android app. Verify the stored text as well as its rendering. [Reference fixtures](https://github.com/eimg/mboard/blob/9b5745e8f91a2c7ffde28f2b8ce892c7a022c773/Tests/Fixtures/GboardBurmese.tsv)

### 2. Offline dictation in the active field

- Capture 16 kHz mono PCM with Android `AudioRecord`. Run the bundled Freococo model through ONNX Runtime off the UI thread. Decode frame IDs with the model vocabulary, collapsing consecutive duplicates and dropping blanks.
- Capture a single utterance with explicit stop, silence detection and a 20-second limit. Allow pauses within a sentence and pass the entire captured audio to recognition. Release capture when the keyboard hides or the active editor changes. Handle denied permission, silence and interruptions with a retry action.
- Track the input session, caret and user edits from microphone tap to recognition completion. Insert automatically only while the original insertion point is verifiable. Offer manual insertion after an edit in the same field and discard pending results on a field switch.
- Use the verified 78 MB source graph as the accuracy baseline. Benchmark a quantized build against the same clips before choosing the model to ship.

**Exit check.** Run a reference recording through the Android decoder, then dictate on a physical phone in airplane mode. Test moving the cursor, typing during recognition, changing apps and hiding the keyboard. Record latency, peak memory, APK size and recognition differences. This completes the first milestone.

### 3. Daily typing and personalization

Add long-press alternatives and stack shortcuts, cursor movement, Burmese completions in unspaced sentences, English predictions, bilingual emoji search, text shortcuts, and controls for themes, height and haptics. Make learning optional and clearable. Suppress learning, suggestions and dictation in password fields.

**Exit check.** Verify that selecting a completion replaces only the intended word fragment. Check long-press alternatives on a narrow phone, and confirm password-field content never appears in subsequent suggestions.

### 4. Voice notes and continuous dictation

Reuse the speech engine in the recorder. Add live transcript preview, a local history with copy, share and delete actions, and a continuous keyboard mode that processes successive phrases until stopped. Evaluate optional Nara SAR and Raj-0.6B re-transcription after measuring device support, model size and recognition quality.

**Exit check.** Record two phrases across a pause, save and reopen a note, and stop capture by leaving the recorder. Verify that recording, cancellation and transcript ownership remain correct when switching between the keyboard and recorder.

### 5. Offline translation and draft editing

Add an explicit one-time download for the Freococo Burmese-to-English model with integrity checks and recovery from an interrupted download. Port the SentencePiece tokenizer and decoder through the Android NDK, replacing the Apple-specific math routines. Use one model installation for notes and keyboard drafts. Evaluate additional target languages separately against available on-device language packs.

**Exit check.** Compare Android output with the reference on fixed Burmese sentences. In airplane mode, translate a saved note and a keyboard draft. Verify Copy and Add Below. Enable Replace only with a verified complete draft, and Undo only while the replacement still matches.

## Release verification

- Run the same typing sequences, audio clips and translation samples against the pinned reference and Android. Record device, Android version, expected result and actual result for each mismatch.
- Exercise a native editor, browser text area and messaging app on an emulator and a physical phone. Cover selection changes, rotation, process recreation, narrow and landscape layouts, large text and TalkBack labels.
- Include model, runtime, dictionary and emoji attributions for the assets actually shipped. Confirm that first-launch typing and dictation work offline, and that downloaded translation continues working after a restart. [Upstream notices](https://github.com/eimg/mboard/blob/9b5745e8f91a2c7ffde28f2b8ce892c7a022c773/THIRD_PARTY_NOTICES.md)
- Run `powershell -File scripts/build-release-apks.ps1` to create one APK per CPU architecture under `app/build/release-apks/v<version>/`. Use the existing Android signing key so users can install updates over previous builds. Attach the APKs to the GitHub release and list ARM64 first for most phones.

The first review deliverable is a debug APK plus the composition and dictation test results from stages 1 and 2. Later stages each add a separately testable capability to the same app.
