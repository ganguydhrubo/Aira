package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.capability.PromptSections
import com.ganguydhrubo.aira.core.prompt.PersonaPrompt
import com.ganguydhrubo.aira.core.prompt.Prompts

/**
 * System prompt: P0 identity (prompts/system/identity.md), P1 general guidelines (system/principles.md, which names no tools),
 * followed by the overall rules for the general tools (capabilities/general.md, the general tools are always there), then the paragraphs given by the core itself and by each capability.
 * A paragraph is present only when that group of tools appears in the tool list sent to the model in this task: the description and the tools come from the same judgement.
 * Assembled once at the start of a task, and not one character different within the task.
 */
object SystemPrompt {
    /**
     * [assistant] is the assistant's name for itself (the "nickname" in the persona), default Aira; cleaned here by [PersonaPrompt.nickname] before it goes into the prompt.
     * When it is not Aira the identity sentence uses it, followed right away by a note: Aira is the name of the App it runs in, and Aira in the later text and tool descriptions means this App and itself.
     * When it is Aira it is byte-for-byte the same as before this parameter existed.
     */
    fun identity(assistant: String = PersonaPrompt.DEFAULT_NICKNAME): String {
        // The nickname falls outside the persona fence, so it is cleaned again here, without relying on the caller having cleaned it
        val name = PersonaPrompt.nickname(assistant)
        return listOfNotNull(
            Prompts.fill(Prompts.system("identity"), mapOf("assistant" to name)),
            if (name == PersonaPrompt.DEFAULT_NICKNAME) null else Prompts.fill(Prompts.read("persona/renamed.md"), mapOf("assistant" to name)),
            Prompts.system("principles"),
            read(GENERAL),
        ).joinToString("\n\n")
    }

    /** After identity, guidelines and general rules the persona layer is attached; without a persona it is returned as it is. */
    fun withPersona(base: String, layer: String?): String = if (layer == null) base else "$base\n\n$layer"

    /**
     * Generates the language directive paragraph from the language preference.
     * When a specific language is chosen (such as English, Japanese), tells the model to use that language for thinking, step notes, tool reasons and the final reply.
     * When empty or system-adaptive, tells the model to follow strictly the language of the user's prompt.
     */
    fun languageDirective(languageTag: String?): String {
        val tag = languageTag?.trim()?.lowercase()
        return when {
            tag == null || tag.isEmpty() || tag == "system" ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
            tag.startsWith("en") ->
                "## Communication & Reasoning Language\nYou must think, formulate all progress notes, tool call reasons, and final replies in English."
            tag.startsWith("ja") ->
                "## 言語設定\nすべての思考、進捗メモ、ツールの理由、および回答は日本語で行ってください。"
            tag.startsWith("es") ->
                "## Directiva de idioma\nDebes pensar, formular todas las notas de progreso, motivos de llamadas a herramientas y respuestas finales en español."
            tag.startsWith("ko") ->
                "## 언어 설정\n모든 생각, 진행 상황 메모, 도구 호출 이유 및 최종 답변은 한국어로 작성해야 합니다."
            tag.startsWith("ar") ->
                "## توجيه اللغة\nيجب عليك التفكير وكتابة جميع ملاحظات التقدم وأسباب استخدام الأدوات والردود النهائية باللغة العربية."
            tag.startsWith("fa") ->
                "## راهنمای زبان\nباید تمام افکار، یادداشت‌های پیشرفت، دلایل فراخوانی ابزارها و پاسخ‌های نهایی را به فارسی بنویسید."
            tag.startsWith("pt") ->
                "## Diretriz de idioma\nVocê deve pensar, formular todas as notas de progresso, motivos de chamada de ferramentas e respostas finais em português."
            tag.startsWith("id") || tag.startsWith("in") ->
                "## Arahan Bahasa\nAnda harus berpikir, menulis semua catatan kemajuan, alasan pemanggilan alat, dan balasan akhir dalam bahasa Indonesia."
            tag.startsWith("ru") ->
                "## Языковая директива\nВы должны думать, формулировать все заметки о ходе выполнения, причины вызова инструментов и окончательные ответы на русском языке."
            tag.startsWith("tr") ->
                "## Dil Yönergesi\nTüm düşünceleri, ilerleme notlarını, araç çağrı nedenlerini ve nihai yanıtları Türkçe olarak oluşturmalısınız."
            else ->
                "## Communication & Reasoning Language\nAlways mirror the language of the user's prompt for all internal thinking, progress notes, tool call reasons, and final replies."
        }
    }

    /** After the base prompt, attach the language directive layer. */
    fun withLanguage(base: String, languageTag: String?): String {
        val directive = languageDirective(languageTag)
        return if (directive.isBlank()) base else "$base\n\n$directive"
    }

    fun assemble(identity: String, sections: List<String>): String = (listOf(identity) + sections).joinToString("\n\n")

    private const val GENERAL = "general"

    /** A paragraph of capability description. */
    internal fun read(name: String): String = Prompts.capability(name)
}

/**
 * The core's own paragraphs, placed before each capability's: which entry the groups expanded on use come from (groups, listing only those given an entry in this task; kept as before after expansion, so the system prompt changes less);
 * how to choose and cooperate between two screens when there are two or more (channels); the handover to the user after a screen is expanded, and the check before ordering or sending (handover);
 * how to read a result that carries the screen itself (inline-screen); and multi-step execution (batch).
 */
internal object CoreSections : PromptSections {
    override fun sections(env: PromptEnv): List<String> = listOfNotNull(
        env.gate(SystemPrompt.read("groups")).takeIf { it.lines().size > 1 },
        SystemPrompt.read("channels").takeIf { env.screens >= 2 },
        SystemPrompt.read("handover").takeIf { env.openScreens >= 1 },
        SystemPrompt.read("inline-screen").takeIf { env.inlineScreen && env.openScreens >= 1 },
        SystemPrompt.read("batch").takeIf { DO_STEPS_TOOL in env.offered },
    ).map(env::gate)
}
