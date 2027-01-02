# Via Link

Android app (`com.via.link`) that lets the owner's other apps, which have no internet permission, use services on their home computer.
The first client is the keyboard Vox. Must run on Android 12.

## Core rules

- **Apps ask for a service by name, such as `llm`.** They can never supply a URL, path, header or model name.
  Only the owner sets servers, in Via Link's settings. `ChatCodec` refuses every field it doesn't know, and `model`, `messages` and
  `stream` in an app's extra parameters. Keep it that way.
- **Apps can pass any other parameter for the request's body** (`ChatOptions.extraJson`), which comes before Via Link's own values.
  Those are only defaults. Don't hard-code something that an app can't change.
- **Only apps signed with the same key as Via Link are accepted.** `CallerGate` asks Android who is calling, on every call, and never
  trusts what the app says. Every binder must call it first in `onTransact`, and must be in `CallerGateTest`. No pairing and no custom permission.
- **The client library checks Via Link's signature before sending anything**, and must not need any permission.
- **Never store or log requests or replies.** The code doesn't log at all, and the build fails on logging calls (`checkNoLogging`).
  The usage list only has app, service and time. Errors must not contain text, the address or the model's name.
- **Messages are never shortened silently.** They are sent completely, or the app gets a reason such as `CONVERSATION_TOO_LONG` or `TOO_LARGE`.

## LLM service

- llama.cpp server with an OpenAI-compatible API over HTTPS. It has no API key, by choice.
- Only `GET /health` and `POST /v1/chat/completions`. The address works with or without `/v1`.
- Ready is HTTP 200 with `{"status":"ok"}`, 503 means loading, anything else is unavailable with a reason.
- Retry once, because DNS sometimes fails. Android remembers a failed lookup for 2 s, so wait longer than that.
  Never retry a chat after it was sent, or the reply would be generated twice.
- Turn thinking off where supported, and never return reasoning as the reply. That needs `enable_thinking: false` and
  `reasoning_effort: "none"`, because some models refuse the first if the server was started with an effort.
  The owner can choose to leave it to the server instead. This is only the default: if an app passes its own settings for thinking,
  send only those, because a mix could conflict.
- Cancel when the client asks for it or dies, which closes the connection, so that the server stops generating.
- Text goes through pipes, because Android limits normal service calls to about 1 MB.
- A status check takes at most 8 s in total, including the retry. Apps can set their own limit for a reply, up to 10 min,
  which overrides the one in the settings.
- Recommended time limits are in `Timeout`. Don't change one without asking the owner.

## Security

- `network_security_config.xml` applies to the whole app: HTTPS only, certificates from the system and from the user, hostname checks
  stay on. It can't be limited to one domain, because the owner sets the servers in the app.
  Don't pin the server's certificate, because Caddy renews it often. Don't follow redirects.
- **`INTERNET` is the only permission of `:app`. `:client` and `:testclient` have none.** The build and the workflow fail on any other.
  AndroidX's internal one isn't needed at the moment. If that ever changes, allow only that one.
- **Keep `targetSdk` at 36.** `compileSdk` can be higher. From 37, Android 17 requires `ACCESS_LOCAL_NETWORK` to reach a home network. Ask the owner first.
- No analytics or trackers, and as few dependencies as possible. `:client` only has Kotlin's standard library.
  `:app` also has OkHttp, for the DNS overrides.
- **This repository is public, and so are build logs and artifacts.** Never commit the owner's server address, IP or model name.
  Use `https://llm.example.com` and `your-model-name` in code, tests, docs, commits and pull requests. `10.0.2.2` is the emulator's fixed address for its host.
- Keep settings out of Android's backup and device transfer: `allowBackup="false"` and both rule files in `res/xml`.

## DNS overrides

- The owner's list of names and IP addresses, in its own screen. Empty at first. Exact names come first, then the longest wildcard.
- **Every service must use `Network`**, which has the only HTTP client. It asks the list first, and the system only if nothing matches.
- If an entry matches, only its IP address is used. If it can't be reached, the service is unavailable. Never fall back to the system's DNS.
- The name stays in the URL, so that TLS and Caddy see it. Never put the IP address into the URL instead.
- An edit applies at once: open connections are closed, and `OverrideDns` being a data class keeps OkHttp from reusing busy ones later.
- Every service's settings show the IP address and where it comes from (`ResolvedAddress`), and have a test button.
- Use `example.com` and `192.0.2.x` in examples, never the owner's names or addresses.

## Interface

The AIDL files are in `client/src/main/aidl`. Installed apps keep using the version they were built with, so never change, remove or
renumber a method or a `Reason` code, only add new ones at the end. `InterfaceCompatibilityTest` compares them with `client/api/v1`.
Version 1 is final. `release-client.yml` publishes the library as a GitHub release, started by hand on `main`. A published version never
changes, because the apps pin its checksum. **Don't publish a version without being asked.**

Use the same Gradle, Android plugin and Kotlin versions as Vox, or older ones. `:client` needs minSdk 21, because Vox has it.

### Later, don't build it yet: ComfyUI

`getService("comfyui")` returns a new interface with its own version, so `ILlmService` and Vox don't change.
ComfyUI keeps the queue, and Via Link only remembers job IDs and which app owns them, so that apps can reconnect and ask for progress.
Images are streamed through file descriptors without storing them. The owner imports workflows, and apps choose one by name.

## Building and testing

Needs JDK 21 and the Android SDK.

```sh
./gradlew check                                     # unit tests, lint, permission and logging checks
./gradlew assembleDebug assembleDebugAndroidTest    # then, with a throwaway Android 12 emulator running:
emulator-tests/run.sh                               # HTTPS, certificates, large text, cancelling, another signature
```

- `.github/workflows/test.yml` runs both, with throwaway keys. It must never use secrets, because it runs for pull requests from forks.
- `.github/workflows/build.yml` builds the signed APKs of Via Link and the test client, on pushes and manual runs.
  It uses the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_PASSWORD` and `KEY_ALIAS`, which must hold the same key as in Vox.
  Never print them, and never add a pull request trigger.
- `.github/verify-apk.sh` checks the finished APKs: not debuggable, permissions, key. Never weaken it.
- Both workflows cancel older runs of the same branch. Actions are pinned to commits.
