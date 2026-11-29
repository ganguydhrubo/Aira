package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.ModelError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelErrorReasonTest {
    @Test fun rateLimitHasStableFailureCode() {
        val failure = StopRules.modelFailed(ModelError.RateLimited(null))
        assertEquals(FailKind.Model, failure.kind)
        assertEquals(FailureCode.ModelRateLimited, failure.code)
        assertEquals(null, StopRules.modelFailed(ModelError.Network()).code)
    }

    /** Model not found: when the model name is known, say which one, where to change it and roughly what a model name looks like; when not known, fall back to the general wording. */
    @Test fun modelNotFoundNamesTheModel() {
        assertEquals(
            "Model \"gemini\" does not exist at this provider. Go to Settings > Model and check the model name (enter the full model ID; for example a Gemini model name looks like gemini-flash-latest) or switch to the matching preset.",
            StopRules.modelFailed(ModelError.ModelNotFound("gemini")).reason,
        )
        assertEquals("The model was not found. Check in Settings > Model that the model name and Base URL are correct.", StopRules.modelFailed(ModelError.ModelNotFound()).reason)
        assertTrue(ModelError.ModelNotFound("gemini").message!!.contains("gemini"))
    }

    /** A 404 may also be a gateway or relay saying something else: when there are the server's words, say them as they are and do not conclude the model does not exist, with the final period not doubled; with no words it is the same as above. */
    @Test fun modelNotFoundCarriesWhatTheServerSaid() {
        assertEquals(
            "When calling model \"group/rpa\", the server replied: none of group/rpa's models is ready. The model name may be wrong, or the service may be temporarily unavailable. " +
                "Go to Settings > Model and check the model name (enter the full model ID; for example a Gemini model name looks like gemini-flash-latest) or switch to the matching preset.",
            StopRules.modelFailed(ModelError.ModelNotFound("group/rpa", "none of group/rpa's models is ready")).reason,
        )
        assertEquals(
            "The server replied: The model `x` does not exist. The model name may be wrong, or the service may be temporarily unavailable. Check in Settings > Model that the model name and Base URL are correct.",
            StopRules.modelFailed(ModelError.ModelNotFound("", "The model `x` does not exist.")).reason,
        )
        val said = StopRules.modelFailed(ModelError.ModelNotFound("m", "gone")).reason
        assertFalse(said.contains("does not exist"))
    }

    /** For the server's original words quoted in a sentence, all three failures that carry them drop only one trailing period; a truncated ellipsis is left alone. */
    @Test fun quotedServerTextDropsOneTrailingPeriod() {
        fun reasons(detail: String) = listOf(
            StopRules.modelFailed(ModelError.ModelNotFound("m", detail)).reason,
            StopRules.modelFailed(ModelError.ChatGptNotEligible(detail)).reason,
            StopRules.modelFailed(ModelError.AccountPlanNotAllowed("ChatGPT", detail)).reason,
        )
        reasons("Not allowed.").forEach { assertTrue(it, it.contains("Not allowed.") && !it.contains("Not allowed..")) }
        reasons("Not allowed!").forEach { assertTrue(it, it.contains("Not allowed!.")) }
        reasons("Not allowed").forEach { assertTrue(it, it.contains("Not allowed.")) }
        reasons("Too long…").forEach { assertTrue(it, it.contains("Too long….")) }
        reasons("Wait...").forEach { assertTrue(it, it.contains("Wait....")) }
    }

    /** A model this account cannot use, or a model that does not support tools: say which one and where to switch, or enable it in the provider console. */
    @Test fun modelNotAvailableNamesTheModel() {
        assertEquals(
            "Model \"qwen-max\" is not enabled for this account or you lack permission to use it. Go to Settings > Model to pick another model, or enable it in the provider console.",
            StopRules.modelFailed(ModelError.ModelNotAvailable("qwen-max", "not activated")).reason,
        )
        assertEquals(
            "Model \"gemma\" does not support tool calls, and Aira works through tools. Go to Settings > Model and pick a model that supports tool calls.",
            StopRules.modelFailed(ModelError.ToolsUnsupported("gemma")).reason,
        )
    }

    /** When the server rejects the thinking effort, keep the parameter error and point to the level setting, and no longer wrongly blame the Base URL or API type. */
    @Test fun rejectedReasoningEffortPointsToTheActualSetting() {
        val detail = "Invalid value: 'ultra'. Supported values are: 'none', 'minimal', 'low', 'medium', 'high', 'xhigh', and 'max'."
        val reason = StopRules.modelFailed(ModelError.ReasoningEffortRejected(detail)).reason
        assertTrue(reason.contains(detail.dropLast(1)))
        assertTrue(reason.contains("set the thinking effort to default"))
        assertFalse(reason.contains("Base URL"))
        assertFalse(reason.contains("API type"))
    }

    /** Whole chain failed: the main message is the primary model's error, followed by each model's status code and a one-line summary (MK-1 batch 2). */
    @Test fun chainFailedLeadsWithPrimaryAndListsTrail() {
        val primary = ModelError.RateLimited(null)
        val e = ModelError.ChainFailed(primary, listOf("inferx-main" to primary, "gemini-backup" to ModelError.Server(400)))
        val reason = StopRules.modelFailed(e).reason
        assertTrue(reason.startsWith(userReason(primary)))
        assertTrue(reason.contains("\"inferx-main\" HTTP 429"))
        assertTrue(reason.contains("\"gemini-backup\" HTTP 400"))
    }

    /** A stream cut has its own wording and does not mention the Base URL; only when it truly cannot be parsed (the format does not match) is the Base URL and API type check suggested. */
    @Test fun serverErrorIncludesQuotedDetailWhenPresentAndOmitsWhenBlank() {
        val withDetail = userReason(ModelError.Server(400, "Invalid schema: Pointer '/\$defs/Filter' does not exist."))
        assertTrue(withDetail.contains("HTTP 400: Invalid schema: Pointer '/\$defs/Filter' does not exist"))
        assertFalse(withDetail.contains("does not exist.)"))

        assertEquals("The model service returned an error (HTTP 500). Try again later.", userReason(ModelError.Server(500, null)))
        assertEquals("The model service returned an error (HTTP 502). Try again later.", userReason(ModelError.Server(502, "   ")))
        assertEquals("The model service returned an error (HTTP 502). Try again later.", userReason(ModelError.Server(502, "<html><body>502 Bad Gateway</body></html>")))

        val redacted = userReason(ModelError.Server(400, "Invalid key sk-1234567890abcdef123456 or Bearer secretToken123456"))
        assertFalse(redacted.contains("sk-1234567890abcdef123456"))
        assertFalse(redacted.contains("secretToken123456"))
        assertTrue(redacted.contains("***"))
    }

    @Test fun streamCutIsNotBlamedOnConfiguration() {
        val cut = StopRules.modelFailed(ModelError.StreamCut()).reason
        assertTrue(cut.contains("connection was cut upstream"))
        assertTrue(cut.contains("after retrying"))
        assertFalse(cut.contains("Base URL"))
        assertFalse(cut.contains("API type"))
        assertTrue(StopRules.modelFailed(ModelError.BadResponse("Streaming response is not valid JSON")).reason.contains("Check that the Base URL and the API type match"))
    }
}
