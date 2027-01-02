package com.via.link

import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.Reason
import com.via.link.client.Role
import com.via.link.ipc.ChatCodec

/** "Test connection" in the settings. Always reports all steps, later ones as NOT_RUN if an earlier one fails. */
internal class ConnectionTest(private val backend: LlmBackend) {
    enum class Step { ADDRESS, CERTIFICATE, HEALTH, CHAT }
    enum class Outcome { PASSED, FAILED, NOT_RUN }
    class Result(
        val step: Step,
        val outcome: Outcome,
        val reason: Reason? = null,
        val certificate: CertificateProblem? = null,
        val httpCode: Int? = null,
    )

    fun run(config: LlmConfig, cancellation: Cancellation): List<Result> {
        val results = mutableListOf<Result>()
        fun pass(step: Step) { results += Result(step, Outcome.PASSED) }
        var step = Step.ADDRESS
        try {
            val health = try {
                backend.health(config, cancellation)
            } catch (e: BackendException) {
                // one request answers the first three steps, so find out how far it got
                step = when (e.reason) {
                    Reason.DNS, Reason.UNREACHABLE -> Step.ADDRESS
                    Reason.CERTIFICATE -> Step.CERTIFICATE
                    else -> Step.HEALTH
                }
                Step.entries.takeWhile { it != step }.forEach(::pass)
                throw e
            }
            pass(Step.ADDRESS)
            pass(Step.CERTIFICATE)
            step = Step.HEALTH
            if (health == Health.LOADING) throw BackendException(Reason.MODEL_LOADING)
            pass(Step.HEALTH)
            step = Step.CHAT
            backend.chat(config, SAMPLE, cancellation)
            pass(Step.CHAT)
        } catch (e: BackendException) {
            results += Result(step, Outcome.FAILED, e.reason, e.certificate, e.httpCode)
        }
        return results + Step.entries.drop(results.size).map { Result(it, Outcome.NOT_RUN) }
    }

    private companion object {
        val SAMPLE = ChatCodec.Request(
            listOf(
                ChatMessage(Role.SYSTEM, "Answer in one short sentence."),
                ChatMessage(Role.USER, "What color is a ripe banana?"),
            ),
            ChatOptions(maxTokens = 256),
        )
    }
}
