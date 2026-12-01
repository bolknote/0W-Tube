# VK audio-probe header check

Test date: 2026-12-01.

## Change

Adapt the principle of yt-dlp's
[HTTP-header forwarding fix](https://github.com/yt-dlp/yt-dlp/commit/356d300e44da7dbb3b5616cc5811103da71ac74b):
checking a media URL must use the same client identity as playback.

VK DASH-audio and HLS-audio probes now use `VkWebClient.USER_AGENT`, as do
the public metadata API and Media3. The legacy metadata request also reuses
this constant instead of repeating its current value. Referers, request limits,
fallback order, normal video selection and other sources are unchanged.
No application dependency was added.

## Regression checks

`VkStreamHeadersTest` serves manifests on loopback and rejects the wrong
User-Agent or Referer with HTTP 400. Before the fix, the three audio-selection
tests fail while the ordinary video test passes. After the fix, all four pass:

- DASH with audio is selected before HLS;
- HLS-only audio uses its separate rendition;
- an unavailable DASH manifest still falls back to HLS audio;
- ordinary video keeps HLS and makes no audio-probe requests.

All 227 Java regression tests and 14 Python prototype tests pass.

## Live check

`VkAudioHeaderProbe` gets fresh anonymous metadata and calls the production
`StreamResolver.inspectVkFiles` for both audio and video. It then reads a DASH
audio BaseURL with `Range: bytes=0-32767`. Tokens and signed CDN URLs are not
printed or saved. It does not download full videos.

| Sample | Old probe | Fixed production audio selection | Audio prefix | Ordinary video |
| --- | --- | --- | --- | --- |
| Ученик чудовища 4К | HTTP 400 | DASH | 32,768 bytes | HLS, unchanged |
| Ученик чудовища (2015) | HTTP 400 | DASH | 32,768 bytes | HLS, unchanged |
| Медведев — Зверев, ATP Finals recording | HTTP 400 | DASH | 32,768 bytes | HLS, unchanged |

These are real JVM HTTP/selection checks, not a projector decoder or audio-driver
test. Public source availability can change independently of the application.

## Reproduce

```sh
./gradlew :app:testDebugUnitTest
classes=app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes
json_jar="$(rg --files "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json" | rg '/json-20240303.jar$' | head -n 1)"
probe_dir="$(mktemp -d)"
javac -encoding UTF-8 -cp "$classes:$json_jar" -d "$probe_dir" research/VkAudioHeaderProbe.java
java -cp "$probe_dir:$classes:$json_jar" ru.tubetv.app.VkAudioHeaderProbe
```

Optional arguments replace the three default VK IDs. The live samples are
expected to expose both `dash_sep` and `hls`.
