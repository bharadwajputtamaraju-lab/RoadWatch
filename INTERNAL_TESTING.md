# RoadWatch 1.0.5 internal hardening handoff

## Astra and Carbon peer review

**This is an isolated internal candidate for stationary qualification first, not a production-certified or already road-qualified release.** Automated results and the exact APK identity are recorded below; real-device recording, thermal and battery results are still required.

The agent runtime identified the reviewers as `gemini-4-carbon` and `gpt-6.3-astra`. This records the runtime-reported model identifiers, not independently verified backend provenance. Opus was unavailable; the substitute default-model review was stopped, and Astra was used only after explicit user approval.

Carbon's initial verdict was **NO-GO until blocking regressions are patched**. It independently identified:

| Finding | Required correction / reason |
|---|---|
| Unknown battery temperature reaches `roundToInt()` in Android Auto | Render unknown safely rather than crash or invent a temperature. |
| A raw incident is saved, then analysis deferral is returned as total failure | Retain and return the saved incident ID, with explicit pending-analysis feedback, to avoid duplicate imports and exports. |
| Re-stamping reconstructs frame GPS validity from incident coordinates | Do not stamp unverified historical or dead-reckoned coordinates as frame GPS. |
| A stateless temperature threshold repeatedly changes camera stream configuration | Use hysteretic thermal policy; avoid recording interruptions from threshold jitter. |
| GPS availability and measurement age are mishandled in strict lookup | Keep unavailable speed distinct from valid location and use measurement-time provenance. |
| Internal UI still offers legal-report language or misleading sharing controls | Keep the internal experience evidence-only, with outbound reporting blocked. |

Carbon also confirmed Astra's findings: thermal rebind can omit the event from the saved clip; unsupported analysis-stream fallback can cause repeated camera restarts; coroutine cancellation does not necessarily finish ML Kit work before bitmap cleanup; one corrupt oldest chunk can block later scanning; scalar acceleration does not establish braking/crash; and GPS interpolation must not mix sample and measurement timelines.

These findings were patched. The reviews began independently, then findings were relayed, followed by a direct Carbon/Astra exchange. Both agreed that delayed CameraX finalization ownership and accumulating automatic raw-file pins were remaining blockers. The fixes and their tradeoffs are described below. Astra's follow-up found two integration gaps: stale completion updating a newer event's UI/emergency state, and a missing explicit event source selecting unrelated footage. Both were patched. Carbon subsequently explicitly agreed with both findings and verified the source corrections; Astra separately agreed with the findings and described fixes. No disagreement remains on those findings. These final two patches preceded the user's new agreement-before-modification instruction; do not claim that workflow was already followed for every change in this round. Neither reviewer supplied physical-device measurements or production certification. Model vendor alone is not evidence that these issues are resolved.

**Required workflow for the next review:** independent findings, reciprocal peer validation, explicit agreement on each finding before modifying code, then verification. Record unresolved disagreements and each reviewer's actual disposition. Parent-relayed notes alone are not mutual agreement.

Official API references informing the review:
- [CameraX recording lifecycle](https://developer.android.com/media/camera/camerax/video-capture)
- [CameraX finalization errors](https://developer.android.com/reference/androidx/camera/video/VideoRecordEvent.Finalize)
- [Coroutine Task.await cancellation](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-play-services/kotlinx.coroutines.tasks/await.html)
- [Android location measurement timestamps](https://developer.android.com/reference/android/location/Location)

## Status and scope

This handoff describes an **implemented internal candidate**, not production certification. The parent owns final verification. Preserve existing debug and release behavior; the isolated internal variant is intended for conservative observation, not enforcement. Physical-device validation remains pending.

**Code inspected during this handoff:** `app/build.gradle.kts` defines version 1.0.5, default `INTERNAL_TESTING=false`, and an `internal` build type derived from debug with `.internal`, `-internal`, and `INTERNAL_TESTING=true`. This is source configuration, not proof of an installed APK. `OnDeviceTrafficObjectDetector` uses MediaPipe image-mode detection with an EfficientDet-Lite2 asset path, category scores, and normalized boxes; those are not vehicle speed measurements. The legacy `ViolationHeuristicAnalyzer` contains fixed percentages and inferences from plate expansion, crossing motion, faces, and sensor triggers. The legacy `CameraMotionAnalyzer` has periodic luma and live face/OCR paths; its internal branch disables live face/OCR.

### Internal candidate — source behavior and limits

- `EvidenceFrameSampler` selects at most 32 timestamps with at least one-second requested spacing. The `IncidentProcessor` internal path requests scaled frames up to 1280×720 using `OPTION_CLOSEST`; decoded frame timing and aspect behavior require device verification.
- The internal path uses a process-wide `tryLock` mutex, a cooperative 60-second coroutine timeout, resource checks before each frame and after OCR awaits, and no internal face detector or face crop. Full-frame and crop OCR tasks drain non-cancellably before their bitmaps/recognizers and the mutex are released. This prevents use-after-recycle/native resource races, but a native hang may exceed 60 seconds; it is not a hard deadline. It runs full-frame OCR per sample; on every fourth sampled index, only when OCR misses and the attempt budget remains, it may detect a vehicle and run a vehicle-crop OCR pass. Both model detection attempts and crop OCR passes are capped at four per clip; model output is not used to assign an offence.
- `EvidenceMotionAnalyzer` groups exact normalized plate strings, rejects invalid/out-of-order inputs, and resets discontinuous or sufficiently old tracks. Its output is unreviewed and describes image-space change only. Exact OCR agreement does not prove a unique physical identity, resolve every track break, or establish full multi-object tracking.
- `processVideoIncident` saves a pending raw incident before calling analysis and returns that saved ID if analysis defers/fails, with an explicit pending reason. This avoids treating a successful raw save as a total failure and duplicating imports. Internal deferred saves skip thumbnail decoding to reduce driving/hot-device work. The internal ring-scanner saves neutral sensor candidates, not braking/crash/offence verdicts; one chunk per run, persisted 15-minute corrupt-chunk cooldown and deterministic output paths prevent head-of-line retry starvation and duplicate saves. Resource deferral is not classified as corrupt media.
- Internal telemetry starts with an offset-zero sample at CameraX Start and uses elapsed-realtime offsets thereafter. Speed/location validity, measurement age, accuracy and provider are explicit. Strict lookup interpolates by actual location measurement times independently of speed availability, rejects stale/out-of-range metadata, and does not extrapolate outside the recorded range. Manual extraction uses historical telemetry, not the current phone position; re-stamping omits unverified frame GPS. Trim sidecars rebase to actual first muxed PTS; merged clips omit unverified frame telemetry. CameraX Start alignment remains approximate, not encoder-PTS calibration.
- Internal analysis resource checks treat the running dashcam service, active recording or Android Auto connection as an active drive. Internal live speed shows `--` when unavailable, history labels raw peak speed unverified, and playback requests strict telemetry lookup. Trimming sidecar writes are gated to internal; stable behavior still needs regression checks.
- Internal thermal protection is enforced regardless of the user setting. Noncritical rebind waits through post-trigger capture; critical shutdown remains immediate. Camera stream shedding uses thermal hysteresis and 20% low-battery entry / 25% recovery, rather than a jittering temperature threshold. Unsupported analysis-stream fallback stays latched until explicit visual-motion off/on or a quality change. Rebinding **may still cause a recording gap**, which requires physical-device measurement. These stream thresholds are distinct from the stricter parked-analysis temperature gate.

### Event preservation: changes and reasons

- Critical interruption snapshots immutable trigger/telemetry/priority/event-ID metadata keyed to the exact recording file before clearing live fields. A delayed Finalize can consume that snapshot after the 800 ms shutdown cleanup, without owning or clearing a newer recording. Completion UI and emergency association are event-ID guarded so event A cannot complete event B.
- An explicitly selected missing/invalid event fails visibly; it never falls back to arbitrary newer footage, including when a file disappears before asynchronous locking. Only an absent event selection retains the ordinary newest-segment behavior. An explicitly associated pre-event-only fallback remains a possible future improvement, not implemented coverage.
- Automatic internal capture uses separate `.event-held` marker references per event instead of renaming raw files to permanent user pins. This preserves manual pin semantics and overlapping events. Holds survive process restart and expire after 24 hours, trading bounded recovery time against indefinite storage growth.
- After a durable pending-incident save, release only that event's references for source files actually preserved. A successful merge releases its constituent references; a single-source fallback does not release an omitted source. Failed saves and omitted sources remain held until expiry or explicit user release. Protection-write failure is logged and shown, with immediate Vault-save attempted; no retention guarantee can survive an unavailable/full filesystem.
- Unit tests cover overlapping holds, restart, selective release, omitted-source expiry, user-pin preservation and explicit missing-event selection. Android callback timing, process death during recording/save and actual clip playback still need physical-device tests.

| Status | Source snapshot / boundary |
|---|---|
| Implemented in source; device validation pending | Internal video exports target `DCIM/RoadWatch Internal`; the on-demand pipeline saves its composite app-privately and requests no gallery image export. The compositor supports an internal gallery path if explicitly requested elsewhere. The header marks the evidence unreviewed and speed not verified; internal banner and EXIF description omit the road-side reference, and unavailable GPS is labeled as such. All three public `WhatsAppDispatcher` entry points return blocked internally. |
| Disabled or deferred by design, verify all paths | Internal live face/OCR analysis and internal on-demand face crops are disabled; model output is not an offence verdict. Automatic capture processing, including priority, is deferred; optional scene-change detection can still trigger a neutral candidate capture. |
| Research, not scientifically closed | Metric velocity, calibrated geometric camera-motion compensation, calibrated confidence, and robust multi-object/physical identity tracking remain unsolved here. No custom-trained model is promised. |

Output safety, all dispatch routes, build-flag isolation and the absence of stable version-code or schema changes remain parent integration checks, not verified end-to-end guarantees.

## Internal safety contract — verification pending

- Unknown/unreviewed is the default when evidence is insufficient. No automatic violation or legal/fault claim; no outbound police reporting from internal paths. Do not infer completion from the existence of an enum or build flag. Check UI text, stored data, exports, dispatch entry points, Android Auto and priority flows, including legacy records.
- Same-plate image observations only: associate observations conservatively; ambiguous OCR, competing/similar plates, track breaks, and identity changes must not be joined. Image-space position/size changes describe observations, not vehicle identity certainty, metric closing velocity, or guilt.
- Keep speed and location provenance explicit: source, timestamp/age, availability and validity; do not treat stale GNSS, absent speed, or changing ego speed as a fresh constant. With insufficient data, show unknown rather than fabricate a value.
- Cool idle and bounded analysis: maintain recording without continuous expensive OCR/face/object scans. Optional approximately 2 FPS live scene change may trigger a neutral candidate capture, not a violation claim. Pause/defer analysis under unsuitable battery or thermal conditions and resume safely when eligible.
- Internally defer automatic capture processing, including priority captures, while preserving the protected flag and SOS behavior; disable immediate background deferred OCR. Power interfaces include `ResourceProtection.read(context)`, nullable `analysisBlockReason(snapshot)`, and `ThermalShieldPolicy.evaluateProtected(snapshot, quality)`. End-to-end behavior remains to be verified.

## Operating workflow

For on-demand review, stop the dashcam service and disconnect Android Auto. Analysis requires a known battery level of at least 20%, no low-battery indication, known battery temperature below 37.5°C, and OS thermal status below moderate where available/required; missing required readings defer work. Background processing additionally requires charging, screen-off and the scheduled device-idle constraint. Only one analysis pipeline runs at a time; the 60-second timeout is cooperative. These guards protect recording and resources, not accuracy or legal validity.

## Why conservative?

| Prior gap | Safe interpretation / requirement |
|---|---|
| Detector categories and boxes | Neither target speed nor violation can be derived directly from a single box. A model score or fixed heuristic percentage is not a calibrated probability. |
| Image motion | Camera/ego motion, parallax, turns, vibration and perspective change the image; no calibrated geometric camera-motion compensation is established. Expansion alone cannot establish wrong-side travel or closing velocity. |
| Faces and helmets | A visible face does not establish a rider, helmet absence, or association with a vehicle. Do not generate a no-helmet claim from it. |
| Junction motion | Cross-traffic can legally move when ego is stopped; signal state, applicable lane and timing cannot be assumed. No signal-jump claim from lateral motion. |
| Road edge | A curb or roadside reference does not establish a footpath, boundaries, or vehicle occupation of it. |
| Impact and braking | Sensor events may support a crash/incident observation, not identify fault or another driver's violation. Preserve emergency access without automatic accusation. |
| OCR identity | Different plates or incorrect OCR in successive frames can contaminate a trajectory; fail closed instead of mixing identities. |
| Resource use | Continuous inference can affect temperature, battery and recording reliability. Bounds and protective gating must be tested on devices, not assumed from source. |

This work does **not** promise metric closing speed, geometric camera-motion compensation, calibrated probabilities, or a custom-trained model. Any future claim requires its own data, calibration and validation.

## Physical-device acceptance matrix — pending

| Scenario | Internal acceptance | Evidence to record |
|---|---|---|
| Variant isolation | Internal package/version suffix and flag match target; debug/release remain unchanged and can coexist as expected. | APK metadata, install/launch results and variant regression. |
| Stationary, indoor, parked; optional scene change on/off | No automatic violation claim or live face/OCR trigger. Scene change may trigger a neutral candidate capture, which remains non-legal; recording and manual actions remain usable. | Repeatable clips, settings and event/UI logs. |
| Ego approaching a same-direction vehicle; turn, shake, occlusion | Expansion or image motion is not labeled wrong-side, metric speed or a violation. | Paired input clips and displayed/stored output. |
| Stopped ego with legally moving cross-traffic; roadside curb | No signal-jump or footpath claim based only on those cues. | Clip and UI/export inspection. |
| Helmeted/unhelmeted people, driver face, multiple people | No no-helmet claim from a visible face; face detection and crops are off in internal analysis. | Clip and saved artifacts. |
| Multiple/similar plates, OCR errors and track interruption | No combined identity/trajectory across ambiguous or different plates; retain unknown when association fails. | Per-frame observations and resulting record. |
| Speed changes, unavailable or stale GNSS | Provenance and freshness remain visible; unavailable/stale values are not represented as current or constant. | Timestamped source inputs and UI/record output. |
| Internal evidence output | Video path and private composite match intended storage; header is unreviewed and speed not verified; no unverified travel-side claim in banner, metadata or exports. | Inspect device files, gallery, rendered image and metadata. |
| Crash, brake, priority capture and SOS | No inferred fault or automatic police dispatch; priority remains protected, processing is deferred, and SOS behavior is preserved. | Protected state, action outcomes and dispatch checks. |
| Resource pressure, concurrent requests, long clips | Resource checks block/defer analysis during active service/Android Auto or unsuitable conditions; one pipeline at a time, max 32 sampled frames at least one second apart, max four object-detector attempts and four vehicle-crop OCR passes internally, retry after timeout/error or pressure; no unintended background OCR. A saved raw incident stays pending if analysis fails. | Controlled resource states, analysis/frame logs, saved state and resumed result. |
| Thermal rebind and sidecar trim | Internal protection remains active when its UI setting is toggled; measure chunk-boundary recording gaps and telemetry alignment. Stable trims do not acquire internal sidecar writes. | Device video timestamps, telemetry, settings and stable regression. |
| Legacy events, manual review, history/export, Android Auto | No internal automatic violation/legal claim or outbound police report via any entry point, including old records; manual recording/review and permitted SOS still work. | UI, stored/exported text and dispatch interception. |

## Physical-device battery, heat and recording regression

Use a safely parked device or prerecorded/replayed inputs; do not stage dangerous driving or real emergency calls. On representative physical devices, record device/OS, build and commit, ambient conditions, charging state, initial battery and temperature, permissions, camera resolution, connectivity, and all test settings. Compare matched debug baseline and internal builds under comparable conditions; the internal variant is debug-derived, so its measurements are not release-performance certification. Agree run duration and battery/temperature/recording-gap limits **before** interpreting results; no such measurements or accepted limits are established here. Pass stationary playback, permissions, storage, thermal interruption/recovery and pending-event tests before any supervised road test. Use a passenger/operator; never interact with the phone while driving.

1. Measure idle recording with optional live scene change off and on; sample battery percentage and available device-reported battery/thermal status at start, regular intervals and end. Note whether plugged in and any throttling or thermal warnings.
2. Exercise manual, automatic and priority events, long clips, repeated/concurrent requests, low-battery and thermal-block paths; note analysis start/stop, deferrals, frame count, resource checks and recovery. Simulate SOS/dispatch safely without contacting real recipients.
3. Check recording continuity and playable output: timestamps, gaps, audio policy, clip duration, protected priority clips, storage behavior, background/foreground transitions and Android Auto where available. Record failures and compare with baseline; do not infer recording health solely from analysis logs.
4. Report actual observations and conditions, unavailable measurements, reproducible regressions and deviations. Escalate unexpected heat, battery drain, lost footage or an outbound report as blockers for internal use until resolved or explicitly accepted by the maintainer.

## Research references — not integrated or validated by this handoff

- [BoT-SORT, arXiv:2206.14651](https://arxiv.org/abs/2206.14651): multi-object association and camera-motion compensation research, not proof of robust same-plate tracking here.
- [TSTTC, arXiv:2309.01539](https://arxiv.org/abs/2309.01539): monocular time-to-contact dataset and baselines; not a validated velocity solution for this app.
- [India Driving Dataset (IDD)](https://idd.insaan.iiit.ac.in/): Indian road-scene dataset, useful for evaluating domain coverage; not proof of applicability to a particular device or task.
- [MediaPipe Object Detector](https://developers.google.com/edge/mediapipe/solutions/vision/object_detector): task/API documentation; model outputs and limitations depend on the actual model and integration.

Before using any dataset, code, weights or model, independently check each asset's license, permitted commercial use, redistribution and attribution, access/privacy and consent requirements, and suitability for Indian conditions. Paper, dataset, code and weights may have different terms. Assess model format, runtime/delegate support, memory, latency, thermal impact, calibration, privacy, failure modes and device coverage before integration; no research component is committed by these links.

## Prioritized architecture backlog — proposed, unresolved

- **P0 — local resource diagnostics:** bounded, user-controlled local diagnostics and explicit export of aggregate battery/thermal, queue and analysis outcomes. Exclude plates, faces, video, location, identifiers, file paths and other personal data; review re-identification risk, retention and export contents before use. No automatic upload.
- **P0 — durable analysis and provenance:** a resumable, idempotent on-device queue with explicit states, bounded retries, atomic transitions, cancellation and process-death recovery; keep raw/protected evidence safe on failures. Define a versioned provenance manifest for input and model versions, frame times, telemetry source/freshness, processing and uncertainty; keep it private and avoid presenting it as proof of fault or legal admissibility.
- **P0 — quantitative device soak gates:** agree representative devices, run durations, battery/thermal and recording-continuity thresholds, repetitions and failure criteria before a release decision. Measure against comparable baselines; record data and exceptions, not invented limits.
- **Later — process isolation:** evaluate a separate analysis process against observed native hangs, memory pressure, recording interference, IPC and recovery costs; do not assume it is mandatory or sufficient.
- **Research backlog:** investigate validated association, calibration, time-to-contact and road-scene datasets separately; keep metric speed and legal inference disabled until justified by independent task-specific evidence. Research does not imply a delivery date or legal guarantee.

## Validation and next owner

**Final frozen-source run, reported by parent:**

```text
.\gradlew.bat :app:testDebugUnitTest :app:testInternalUnitTest :app:assembleInternal :app:compileReleaseKotlin :app:lintInternal --continue --no-daemon --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8'
```

- Debug and internal unit tests: **101 each**, zero failures, errors or skips, confirmed by test XML after the final event-identity/missing-source corrections. `assembleInternal` and `compileReleaseKotlin` passed; `git diff --check` passed.
- Overall Gradle exit **1**: `lintInternal` has **one error and 57 warnings**. The error is the existing main-manifest `CALL_PHONE` declaration without an optional telephony feature; parent checked the pattern against original HEAD `3a4254b`. No lint suppression or baseline was added. Two earlier indentation findings did not recur in the final run.
- Final internal APK: `app/build/outputs/apk/internal/app-internal.apk`; aapt2 reports label `RoadWatch Internal`, package `com.civicdrivelabs.roadwatch.internal`, version code `8`, version `1.0.5-internal`. Size: **156,340,748 bytes**. SHA-256: `8A760C5FAA9AA851BE34509F068CB31BFDD2F8BD73A0794401C100FB50FB3F5D`.
- Generated debug and release configuration reports unsuffixed `com.civicdrivelabs.roadwatch`, code `8`, version `1.0.5`, and `INTERNAL_TESTING=false`.

**Reviewer dispositions:** Astra explicitly agreed with both final integration findings and judged the described corrections **READY for final verification**, subject to automated checks and physical-device gates. Carbon explicitly agreed with both findings, verified the source corrections and returned **APPROVE on internal candidate code correctness**, with road/thermal/Android Auto/camera-hardware gates still pending. The subsequent final automated results are recorded above. Neither disposition certifies real-device performance or public production readiness.

**Still pending:** installation, physical-device acceptance matrix and battery/thermal/recording soak evidence. No device measurements are claimed. The inherited lint error remains visible; do not describe the combined Gradle command as fully green. Parent owns follow-up on the lint blocker and device validation. The working stable version is not replaced or published by this topic branch.
