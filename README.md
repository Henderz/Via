# Via Link

An Android app that lets my other apps, which have no internet permission, use services on my home computer.

- Apps ask for a service by name. Only the settings of Via Link decide which server and model that is.
- Only apps signed with the same key as Via Link are accepted. Android tells who is calling, and it's checked on every call.
- HTTPS only. Certificates from the system and those installed by the user are trusted, and the name must match.
- A list of DNS overrides can lead names, including wildcards such as `*.example.com`, to fixed IP addresses for all services.
- Requests and replies are never stored or logged. Via Link shows only which app used which service, and when.
- `INTERNET` is its only permission.

The only service for now is `llm`, a [llama.cpp](https://github.com/ggml-org/llama.cpp) server behind a reverse proxy such as Caddy.

## Setup

1. If your server has its own root certificate, such as Caddy's, install it in Android's settings as a **CA certificate**.
2. Install the Via Link APK from the newest run of [Build signed APKs](../../actions/workflows/build.yml).
3. Open Via Link, enter the address (such as `https://llm.example.com`) and the model's name, tap **Test connection**, then **Save**.
   If the phone's DNS doesn't know the name, add it under **DNS overrides**.

Leave llama.cpp's `--context-shift` off, which is its default. With it, the server drops the oldest text when a long reply fills its memory.
Without it, apps are told that the conversation is too long or that the reply was cut off.

If it fails while another app is in use, set Via Link's battery use to *Unrestricted* and allow it to use data while Data Saver is on.

## Client library

```kotlin
val via = ViaLink(context)
val call = via.llm.chat(listOf(ChatMessage(Role.USER, "Hello"))) { result ->
    when (result) {
        is ChatResult.Reply -> show(result.text)
        is ChatResult.Failed -> explain(result.reason) // such as MODEL_LOADING or CONVERSATION_TOO_LONG
        ChatResult.Cancelled -> Unit
    }
}
call.cancel()
```

Anything else that llama.cpp understands can be passed on for each chat, and comes before Via Link's defaults:

```kotlin
ChatOptions(extraJson = """{"reasoning_effort":"low","top_k":20}""")
```

Only `model`, `messages` and `stream` are refused.

It needs no permission and has no dependencies besides Kotlin's standard library. It is published as a [release](../../releases):

```kotlin
repositories {
    exclusiveContent {
        forRepository {
            ivy {
                url = uri("https://github.com/Henderz/Via/releases/download")
                patternLayout { artifact("client-v[revision]/[module]-[revision].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("com.via.link", "client") }
    }
}
dependencies {
    implementation("com.via.link:client:1.0.0@aar")
}
```

The release notes have the SHA-256 for `gradle/verification-metadata.xml`.

`testclient` is a tiny app that uses it. See [CLAUDE.md](CLAUDE.md) for the rules of this project and how to build it.

## License

[Apache-2.0](LICENSE). Not affiliated with llama.cpp or Caddy.
