# Via Link

An Android app that lets my other apps, which have no internet permission, use services on my home computer.

- Apps ask for a service by name. Only the settings of Via Link decide which server and model that is.
- Only apps signed with the same key as Via Link are accepted. Android tells who is calling, and it's checked on every call.
- HTTPS only, and only certificates that were installed on the phone by its user are trusted.
- Requests and replies are never stored or logged. Via Link shows only which app used which service, and when.
- `INTERNET` is its only permission.

The only service for now is `llm`, a [llama.cpp](https://github.com/ggml-org/llama.cpp) server behind a reverse proxy such as Caddy.

## Setup

1. Install the root certificate of your server in Android's settings, as a **CA certificate**. Certificates from public authorities are not accepted.
2. Install the Via Link APK from the newest run of [Build signed APKs](../../actions/workflows/build.yml).
3. Open Via Link, enter the address (such as `https://llm.example.com`) and the model's name, tap **Test connection**, then **Save**.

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

It needs no permission and has no dependencies besides Kotlin's standard library. It isn't published yet.
`testclient` is a tiny app that uses it. See [CLAUDE.md](CLAUDE.md) for the rules of this project and how to build it.

## License

[Apache-2.0](LICENSE). Not affiliated with llama.cpp or Caddy.
