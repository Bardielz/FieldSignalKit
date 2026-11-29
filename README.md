# FieldSignalKit

Shared Kotlin libraries for microphone capture, recording state, time-aligned sensor context and Android telemetry. Originally extracted from [KoeMemo](https://github.com/Bardielz/koememo) at commit `503ecc9`.

| Gradle module | Responsibility |
| --- | --- |
| `:recording:domain` | Recording configuration, state and stop rules on the JVM |
| `:recording:application` | Start, pause and resume use cases, capture ports, silence gating and diagnostics |
| `:contracts:audio` | Segment integrity, recording timeline, sensor windows and the [versioned transfer protocol](contracts/README.md) |
| `:android:capture` | Android microphone input, encoding and segmented AAC output. Mono by default, with opt-in negotiated mono/stereo AAC input. |
| `:android:telemetry` | Battery observations, device metrics and sync diagnostics |

## Build

Use JDK 17 and Android SDK Platform 35. From this repository run:

```sh
./gradlew :recording:domain:test :recording:application:test :contracts:audio:test :android:capture:testDebugUnitTest :android:capture:assembleDebug :android:telemetry:assembleDebug
```

## Use from another build

Check out a pinned revision, add `includeBuild("path/to/FieldSignalKit")` to the consumer's Gradle settings, then declare only the libraries needed:

```groovy
dependencies {
    implementation 'io.github.bardielz.fieldsignalkit:capture'
    implementation 'io.github.bardielz.fieldsignalkit:audio'
}
```

Gradle substitutes the local modules by group and name. Android consumers supply microphone permissions, lifecycle, and foreground service policy. JVM consumers of the audio protocol supply an `org.json` implementation at runtime (e.g. `org.json:json:20240303`); Android provides it in the framework. Existing Kotlin namespaces and v1 wire identifiers are preserved for deployed clients.
