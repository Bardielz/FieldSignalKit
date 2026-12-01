# FieldSignalKit

Shared Kotlin libraries for microphone capture, recording state, time-aligned sensor context and Android telemetry. Originally extracted from [KoeMemo](https://github.com/Bardielz/koememo) at commit `503ecc9`.

| Gradle module | Responsibility |
| --- | --- |
| `:recording:domain` | Recording configuration, state and stop rules on the JVM |
| `:recording:application` | Start, pause and resume use cases, capture ports, silence gating and diagnostics |
| `:contracts:audio` | Segment integrity, recording timeline, sensor windows and the [versioned transfer protocol](contracts/README.md) |
| `:android:capture` | Android microphone input, encoding and segmented AAC output. Mono by default, with opt-in negotiated mono/stereo AAC input. |
| `:android:telemetry` | Battery observations, device metrics and sync diagnostics |
| `:android:peer-transport` | Duplex peer streams and optional pinned TLS over an existing IPv4 Wi-Fi network. No Google Play services dependency. |
| `:android:wear-peer` | Reachable Wear peers, channel setup, cancellation and incoming-channel dispatch via Google Play services. |

A consumer supplies capability names, channel paths, upgrade version, transfer policy and its payload protocol. Use `WearPeers` and `WearPeerListener` on a worker thread. Negotiate an upgrade only with peers advertising the matching application protocol version. After flushing existing protocol data, call `WifiPeer.host` and `WifiPeer.join` on opposite ends of the authenticated control stream. A null result on both ends leaves that stream usable; a control I/O failure terminates the attempt. Close both streams on cancellation. The default wire format uses the active Wi-Fi address. Consumers negotiating a new channel version may pass `routeHints = true` on both ends. The joining peer then shares its Wi-Fi IPv4 prefix and gateway over the control stream. The host selects an on-link Wi-Fi address, or tries to bind the reported on-link gateway locally when tethering. The joining peer pins the host’s Android Keystore certificate via the control stream. The listener checks a one-time bearer secret before accepting an HTTPS CONNECT tunnel. No public proxy or discovery broadcasts are used.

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
