# FieldSignalKit

Shared Kotlin libraries for microphone capture, recording state, time-aligned sensor context and Android telemetry. Originally extracted from [KoeMemo](https://github.com/Bardielz/koememo) at commit `503ecc9`.

| Gradle module | Responsibility |
| --- | --- |
| `:recording:domain` | Recording configuration, state and stop rules on the JVM |
| `:recording:application` | Start, pause and resume use cases, capture ports, silence gating and diagnostics |
| `:contracts:audio` | Segment integrity, recording timeline, sensor windows and the [versioned transfer protocol](contracts/README.md) |
| `:media:audio-core` | JVM frame clocks, intervals, PCM conversion and metering, bounded buffering, enhancement, ADTS and Ogg Opus prefix validation |
| `:media:segments` | JVM AAC and Opus writers for encoded packets. The host supplies the directory, prefix and commit callback. |
| `:speech:clustering` | Spectral clustering of bounded speaker embedding windows, independent of transcription or identity persistence |
| `:speech:processing` | JVM transcript revisions, endpoint handling and recognizer interfaces. Non-16 kHz input needs the native resampler. |
| `:android:audio-input` | Microphone input and device selection without encoders, recording state or speech models |
| `:android:capture` | Compatible recording backend with segmented AAC and Opus writers |
| `:android:media-io` | Track enumeration, selection, mono decode with presentation timestamps, AAC/Opus encoder setup and packet access |
| `:android:pcm-frontend` | PCM resampling for four ABIs, independent of recording and speech recognition |
| `:android:streaming-asr` | ARM64 GGUF CPU worker with the PCM frontend |
| `:android:asr-extensions` | Optional accelerated worker, text worker and Fun VAD JNI bindings |
| `:android:streaming-bundle` | Standalone CPU compatibility AAR. Do not include alongside modular dependencies. |
| `:android:telemetry` | Battery observations, device metrics and sync diagnostics |
| `:android:peer-transport` | Duplex peer streams and optional pinned TLS over an existing IPv4 Wi-Fi network. No Google Play services dependency. |
| `:android:wear-peer` | Reachable Wear peers, channel setup, cancellation and incoming-channel dispatch via Google Play services. |

A consumer supplies capability names, channel paths, upgrade version, transfer policy and its payload protocol. Use `WearPeers` and `WearPeerListener` on a worker thread. Negotiate an upgrade only with peers advertising the matching application protocol version. After flushing existing protocol data, call `WifiPeer.host` and `WifiPeer.join` on opposite ends of the authenticated control stream. A null result on both ends leaves that stream usable; a control I/O failure terminates the attempt. Close both streams on cancellation. The default wire format uses the active Wi-Fi address. Consumers negotiating a new channel version may pass `routeHints = true` on both ends. The joining peer then shares its Wi-Fi IPv4 prefix and gateway over the control stream. The host selects an on-link Wi-Fi address, or tries to bind the reported on-link gateway locally when tethering. The joining peer pins the host’s Android Keystore certificate via the control stream. The listener checks a one-time bearer secret before accepting an HTTPS CONNECT tunnel. No public proxy or discovery broadcasts are used.

## Optional platform adapters

Consumers select modules explicitly. No recording, playback or inference module pulls in the device modules. Run `./gradlew verifyDeviceIsolation` to check the resolved Android graphs.

| Module | Responsibility |
| --- | --- |
| `:devices:device-contracts` | Portable wear signal and performance probe contracts, sensor batching policy |
| `:devices:wear-sensors` | Motion, heart rate and wear-state delivery with acquisition timestamps. Raw vendor values do not imply wear transitions. |
| `:devices:samsung-performance` | An explicit Samsung SDK probe. The standard build contains no proprietary SDK. Supply an absolute `-PsamsungPerformanceJar` path for local, authorized builds. |
| `:devices:audio-routing` | Resolve Android input and communication endpoints, select and release a Bluetooth route. No recorder or codec dependency. |
| `:media:signal`, `:android:audio-input` | Order format candidates independently, then negotiate the actual microphone and encoder capabilities. Callers may also supply PCM directly. |
| `:android:media-playback` | File playback with the system player or Media3 for Ogg/Opus |
| `:android:inference-android` | Android ABI and SoC discovery, model verification, memory checks, GGUF placement and text workers |
| `:android:asr-extensions` | Optional accelerator and text binaries, OpenCL and DSP manifest declarations. Bundled executables require extracted native libraries. |
| `:android:sherpa-speech` | Zipformer streaming, SenseVoice and speaker segmentation/embeddings |
| `:android:voice-onnx` | Silero VAD adapter. The consumer supplies the model asset. |

The portable build includes `:devices:device-contracts` independently of Android. Code using WearSample, WearSignalSource, WearSubscription, PerformanceProbe, ProbeResult or SensorBatchPolicy now imports them from `io.github.bardielz.fieldsignalkit.devices`. Applications retain permissions, model installation, identity policy and storage. Hardware candidates remain provisional until the worker confirms initialization.

## Build

Use JDK 17 and Android SDK Platform 35. Native builds also use Python 3, Git and NDK 27.2.12479018. The [build script](engines/build_android.py) verifies upstream artifacts by SHA-256. Supply weights and choose the device backend in the host. The pure JVM tests require no native runtime.

```sh
./gradlew :inference:runtime:jvmTest :media:audio-core:test :media:segments:test :speech:clustering:test :speech:processing:test :android:media-io:testDebugUnitTest
./gradlew :android:streaming-asr:testDebugUnitTest :android:streaming-bundle:assembleRelease
./gradlew :recording:domain:test :recording:application:test :contracts:audio:test :android:capture:testDebugUnitTest :android:capture:assembleDebug :android:telemetry:assembleDebug
```

## Use from another build

For interleaved stereo input, include only `io.github.bardielz.fieldsignalkit:pcm-frontend`. Use one converter per stream. The callback borrows the output until it returns.

```kotlin
import io.github.bardielz.fieldsignalkit.media.MonoPcmConverter

fun convert(blocks: Sequence<FloatArray>, consume: (FloatArray) -> Unit) {
    MonoPcmConverter(44100, 2, 24000, emit = consume).use { converter ->
        blocks.forEach(converter::accept)
        converter.finish()
    }
}
```

Check out a pinned revision, add `includeBuild("path/to/FieldSignalKit")` to the consumer's Gradle settings, then declare only the libraries needed:

```groovy
dependencies {
    implementation 'io.github.bardielz.fieldsignalkit:capture'
    implementation 'io.github.bardielz.fieldsignalkit:audio'
}
```

Gradle substitutes the local modules by group and name. Android consumers supply microphone permissions, lifecycle, and foreground service policy. JVM consumers of the audio protocol supply an `org.json` implementation at runtime (e.g. `org.json:json:20240303`); Android provides it in the framework. Existing Kotlin namespaces and v1 wire identifiers are preserved for deployed clients.

## Portable consumers

The standalone build under `portable/` has no Android SDK or NDK dependency. The `:media:signal` module exposes PCM operations, gain conditioning and media time. The `:inference:runtime` module provides typed engine ports, capacity and fallback policies, evidence offsets, coverage and placement receipts. Backend identifiers are diagnostic details. The host serializes capacity mutations and supplies execution, storage and clocks. The SHA-256 file adapter is JVM-only.

```sh
./gradlew -p portable jvmTest
# On macOS
./gradlew -p portable -PnativeTargets=true compileKotlinMacosArm64 compileKotlinIosArm64 compileKotlinIosSimulatorArm64
# On Windows
gradlew.bat -p portable -PnativeTargets=true compileKotlinMingwX64
```

Native targets produce Kotlin libraries. A native audio driver, model binding, Swift framework or Windows application is a separate integration.
