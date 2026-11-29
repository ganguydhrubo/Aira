package com.ganguydhrubo.aira.core.general

import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Wordings in each language for asking it to remember, edit or delete. Each sentence has an English gloss after it, and [Sample.want] true means it counts as an explicit request by the user this turn.
 * Save sentences are judged the way [MemoryTools] uses them: split into clauses with [UserUtterances.quotedClauses] first and then judged clause by clause; for edit / delete the quote and the whole sentence are this same sentence.
 * To recognise a new wording, add a row to the table of the matching language; to stop recognising a language, delete its whole block in [MemoryRequests], and [languages] will remind you to change this.
 * The English wordings are guarded by the existing cases in MemoryToolsTest and are not repeated here.
 */
class MemoryRequestsTest {
    private class Sample(val text: String, val want: Boolean, val note: String)

    private fun assertRemember(vararg samples: Sample) {
        for (s in samples) {
            val said = UserUtterances().apply { add(s.text) }
            assertEquals(s.note + "'" + s.text + "'", s.want,
                said.quotedClauses(s.text).any { clauses -> clauses.any(MemoryRequests::asksToRemember) })
        }
    }

    private fun assertEdit(op: String, vararg samples: Sample) {
        for (s in samples) assertEquals("[$op] " + s.note + "'" + s.text + "'", s.want, MemoryRequests.requested(op, s.text, listOf(s.text)))
    }

    @Test fun languages() {
        assertEquals(listOf("en", "ja", "ko", "ru", "es", "pt", "tr", "ar", "fa", "vi", "id"), MemoryRequests.languages)
    }

    @Test fun japanese() {
        // ---- Japanese ----
        assertRemember(
            // asks to save
            Sample("この住所は覚えておいて", true, "remember this address"),
            Sample("私の誕生日を覚えといて", true, "remember my birthday"),
            Sample("その件は記憶しておいてください", true, "please note that down"),
            Sample("この設定は保存して", true, "save this setting"),
            Sample("私のアレルギーは忘れないでね", true, "do not forget my allergy"),
            Sample("住所は覚えないで、好きな色は覚えておいて", true, "do not note the address, note the favourite colour"),
            // asks not to save
            Sample("この情報は覚えないで", false, "do not remember this info"),
            Sample("この情報は記憶しないでください", false, "please do not remember this info"),
            // questions, statements, only mentioning the word for memory
            Sample("この前の住所は覚えてる？", false, "do you remember the earlier address"),
            Sample("私はそれを覚えていない", false, "I do not remember it"),
            Sample("昨日のことは覚えてた？", false, "did you remember yesterday"),
            Sample("あなたの記憶機能はどう動きますか", false, "how does your memory feature work"),
            Sample("記憶について教えて", false, "tell me about memory"),
            // adversarial samples: the speaker remembers it themselves, a polite question, asking the other to remember
            Sample("これ、絶対覚えておくね", false, "I will definitely remember this (speaker remembers)"),
            Sample("明日までに覚えておきます", false, "I will remember by tomorrow"),
            Sample("みんなで覚えておこう", false, "let us all remember"),
            Sample("この件は覚えておこうと思います", false, "I plan to remember this"),
            Sample("この住所は覚えておけよ", true, "you must remember this address"),
            Sample("この件は覚えてくれる？", true, "can you remember this for me"),
            Sample("昨日の件は覚えてたよね", false, "you remembered yesterday's matter, right"),
            Sample("あの住所は記憶にありますか", false, "is that address in your memory"),
        )
        assertEdit(
            "update",
            // asks to edit / delete
            Sample("その住所の記憶を新しいものに変更して", true, "change the address memory to a new one"),
            Sample("明日の予定の記憶を修正して", true, "fix the memory about tomorrow's plan"),
            Sample("その記憶をもう少し短くして", true, "make that memory a bit shorter"),
            // asks not to edit / delete
            Sample("その記憶は変更しないで", false, "do not change that memory"),
            // does not ask to edit / delete
            Sample("もし私が引っ越したら、住所の記憶を変更して", true, "if I move, change the address memory"),
            Sample("その記憶は変更しないといけない", true, "that memory has to be changed"),
            Sample("記憶の編集画面はどこ？", false, "where is the memory edit screen"),
            Sample("その記憶には触らないで", false, "do not touch that memory"),
            Sample("住所の記憶の編集をお願いします", true, "please edit the address memory"),
        )
        assertEdit(
            "delete",
            // asks to edit / delete
            Sample("古い住所の記憶は削除して", true, "delete the old address memory"),
            Sample("その記憶を消して", true, "erase that memory"),
            Sample("私の誕生日は忘れて", true, "forget my birthday"),
            // asks not to edit / delete
            Sample("その記憶は消さないで", false, "do not erase that memory"),
            Sample("住所の記憶は削除しないでね", false, "do not delete the address memory"),
            Sample("そのままにしておいて", false, "leave it as it is"),
            // only a question
            Sample("もし私が「その記憶を削除して」と言ったら、あなたはどう対応しますか", false, "if I say delete that memory, how will you respond"),
            // does not ask to edit / delete
            Sample("その記憶はいつ登録したもの？", false, "when was that memory saved"),
            Sample("その記憶を消していい？", true, "is it ok to erase that memory"),
            Sample("もし「削除して」と言ったらどうなる？", false, "if I say delete, what happens"),
            Sample("古い住所は削除しなければならない", true, "the old address must be deleted"),
            Sample("その記憶は残しておいて", false, "leave that memory"),
            Sample("削除ボタンはどこ？", false, "where is the delete button"),
            Sample("その記憶を削除", true, "delete that memory"),
            Sample("削除ってどういう意味？", false, "what does delete mean"),
        )
    }

    @Test fun korean() {
        // ---- 한국어 ----
        assertRemember(
            // asks to save
            Sample("이 주소 기억해 줘", true, "remember this address"),
            Sample("제 생일을 기억해 두세요", true, "remember my birthday"),
            Sample("이거 꼭 기억해놔", true, "be sure to remember this"),
            Sample("저는 고양이 알레르기가 있으니까 잊지 마세요", true, "I am allergic to cats, do not forget"),
            Sample("이 정보는 저장해 둬", true, "save this info"),
            Sample("그건 기억하지 말고, 이것만 기억해", true, "do not remember that, only this"),
            Sample("이거 기억하고 있어 줘", true, "keep remembering this for me"),
            // asks not to save
            Sample("이건 기억하지 마세요", false, "do not remember this"),
            Sample("그 정보는 저장하지 마", false, "do not save that info"),
            Sample("이건 잊어버려", false, "forget this"),
            Sample("기억에서 지워 버려", false, "wipe from memory"),
            // questions, statements, only mentioning the word for memory
            Sample("제 주소 기억나?", false, "do you remember my address"),
            Sample("어제 뭐 먹었는지 기억해요?", false, "do you remember what you ate yesterday"),
            Sample("제가 알레르기 있죠, 기억나요?", false, "I have an allergy, remember?"),
            Sample("기억 안 나?", false, "can you not recall"),
            Sample("기억력이 어떻게 작동해?", false, "how does memory work"),
            Sample("이건 기억할게요", false, "I will remember this"),
            Sample("이걸 기억해야 해", false, "this must be remembered (no one asked)"),
            Sample("그 얘기 기억하고 있어?", false, "do you remember that story"),
        )
        assertEdit(
            "update",
            Sample("그 기억 좀 수정해 줘", true, "fix that memory for me"),
            Sample("주소 기록을 새 주소로 변경해 주세요", true, "please change the address record to the new address"),
            Sample("그 기억을 좀 더 짧게 줄여 줘", true, "shorten that memory a bit"),
            Sample("옛날 주소 기억을 고쳐 줘", true, "fix the old address memory"),
            Sample("그 기억은 바꾸지 마세요", false, "please do not change that memory"),
            Sample("수정 화면은 어디서 열어?", false, "where do I open the edit screen"),
            Sample("만약 이사 가면 주소 기억을 바꿔 줘", true, "if I move, change the address memory"),
            // "안" counts as a negation with or without a space
            Sample("그건 안 바꿔도 돼", false, "no need to change that"),
            Sample("그건안바꿔도 돼", false, "no need to change that (no space)"),
        )
        assertEdit(
            "delete",
            Sample("그 기억 삭제해 줘", true, "delete that memory"),
            Sample("옛날 주소 기억은 지워 버려", true, "erase the old address memory"),
            Sample("그 기억을 없애 줘", true, "remove that memory"),
            Sample("그건 잊어버려", true, "forget that"),
            Sample("그 기억 좀 삭제", true, "that memory, delete"),
            Sample("그 기억을 삭제해도 돼?", true, "is it ok to delete that memory"),
            Sample("그 기억은 삭제하지 마", false, "do not delete that memory"),
            Sample("주소 기억은 지우지 마세요", false, "please do not erase the address memory"),
            Sample("그대로 남겨 줘", false, "leave it as is"),
            Sample("그냥 냅둬요", false, "just leave it"),
            Sample("삭제 버튼이 어디 있어?", false, "where is the delete button"),
            Sample("만약 제가 그 기억을 지우라고 하면 어떻게 할 거야?", false, "if I tell you to erase that memory, what will you do"),
            // "안" counts as a negation with or without a space
            Sample("그 기억은 안 지워도 돼", false, "no need to delete that memory"),
            Sample("그건안지워도 돼", false, "no need to delete that (no space)"),
        )
    }

    @Test fun russian() {
        // ---- Русский ----
        assertRemember(
            // asks to save
            Sample("Запомни мой новый адрес: улица Ленина, 5", true, "remember my new address: Lenin street 5"),
            Sample("Пожалуйста, запомните, что я вегетарианец", true, "please remember that I am a vegetarian"),
            Sample("Сохрани это в памяти", true, "save this in memory"),
            Sample("Возьми на заметку: я не пью кофе", true, "take note: I do not drink coffee"),
            Sample("Не забудь, что у меня аллергия на арахис", true, "do not forget I am allergic to peanuts"),
            Sample("Мой номер запиши себе", true, "write down my number"),
            Sample("Держи в уме, что по пятницам я ухожу рано", true, "keep in mind I leave early on Fridays"),
            Sample("Помни, что я предпочитаю чай", true, "remember I prefer tea"),
            // asks not to save
            Sample("Не запоминай этот номер", false, "do not remember this number"),
            Sample("Не нужно сохранять это", false, "no need to save this"),
            Sample("Это не надо запоминать", false, "no need to remember this"),
            Sample("Забудь про старый адрес", false, "forget the old address"),
            Sample("Можно не запоминать", false, "no need to remember"),
            // questions, statements, only mentioning the word for memory
            Sample("Ты помнишь, какой у меня адрес?", false, "do you remember my address"),
            Sample("Вы помните, что я говорил?", false, "do you remember what I said"),
            Sample("Я помню, что ты говорил", false, "I remember what you said"),
            Sample("Я запомнил этот адрес", false, "I remembered this address"),
            Sample("Я запомню это", false, "I will remember this"),
            Sample("Как работает твоя память?", false, "how does your memory work"),
            Sample("Запиши видео с экрана", false, "record a screen video (here the verb means record)"),
            Sample("Не забудьте, что завтра встреча", true, "do not forget the meeting tomorrow"),
            Sample("Забудь, что я говорил про чай", false, "forget what I said about tea"),
            Sample("Запиши мой новый номер", true, "write down my new number"),
            Sample("Запиши разговор", false, "record the call"),
            Sample("Не хочу, чтобы ты запоминал мой адрес", false, "I do not want you to remember my address"),
            Sample("Не надо ничего запоминать", false, "no need to remember anything"),
            Sample("Не забудь запомнить этот адрес", true, "do not forget to remember this address"),
            // the "не" at the end of "мне" is not a negation
            Sample("Запомни: мне нужно записать сына в школу", true, "remember: I need to enrol my son in school"),
            Sample("Этот адрес не сохраняй", false, "do not save this address"),
        )
        assertEdit(
            "update",
            Sample("Измени запись про адрес: теперь я живу в Казани", true, "change the address record: I now live in Kazan"),
            Sample("Обнови мою запись о дне рождения", true, "update my birthday record"),
            Sample("Сделай эту запись короче", true, "make this record shorter"),
            Sample("Ничего не меняй", false, "change nothing"),
            Sample("Где журнал изменений?", false, "where is the change log (a noun)"),
            Sample("Проверь обновления приложения", false, "check app updates"),
            Sample("Если перееду, измени запись про адрес", true, "if I move, change the address record"),
            Sample("Не хочу ничего менять", false, "I do not want to change anything"),
            // the "не" at the end of "мне" is not a negation
            Sample("Помоги мне изменить запись об адресе", true, "help me change the address record"),
            Sample("Запись об адресе пока не меняй", false, "do not change the address record for now"),
        )
        assertEdit(
            "delete",
            Sample("Удали запись про старый адрес", true, "delete the record about the old address"),
            Sample("Вычеркни старый адрес из памяти", true, "cross the old address out of memory"),
            Sample("Забудь мой прежний номер", true, "forget my former number"),
            Sample("Не удаляй запись про адрес", false, "do not delete the address record"),
            Sample("Не забудь мой адрес", false, "do not forget my address"),
            Sample("Оставь всё как есть", false, "leave everything as it is"),
            Sample("Не трогай эту запись", false, "do not touch this record"),
            Sample("Где кнопка удаления?", false, "where is the delete button"),
            Sample("Если я попрошу удалить эту запись, что ты сделаешь?", false, "if I ask you to delete this record, what will you do"),
            Sample("Что бы ты сделал, если бы я попросил удалить это?", false, "what would you do if I asked you to delete this"),
            Sample("Ни в коем случае не удаляй", false, "never delete"),
            Sample("Не надо ничего удалять", false, "no need to delete anything"),
            Sample("Удали, пожалуйста, запись про адрес", true, "please delete the address record"),
            Sample("Не хочу, чтобы ты удалял эту запись", false, "I do not want you to delete this record"),
            Sample("Забудь старую запись", true, "forget the old record"),
            Sample("Я не уверен, но если что — удали запись про старый адрес", true, "not sure, but if so delete the old address record"),
            // the "не" at the end of "мне", "телефоне" and "машине" is not a negation
            Sample("Помоги мне удалить запись о старом адресе", true, "help me delete the record about the old address"),
            Sample("Мне нужно удалить запись о старом адресе", true, "I need to delete the record about the old address"),
            Sample("Запись о старом телефоне удали", true, "delete the record about the old phone"),
            Sample("Запись о машине хочу удалить", true, "I want to delete the record about the car"),
            Sample("Запись про адрес не удаляй", false, "do not delete the address record"),
            Sample("Мне не нужно удалять эту запись", false, "I do not need to delete this record"),
            Sample("Эту запись я не хочу удалять", false, "I do not want to delete this record"),
        )
    }

    @Test fun spanish() {
        // ---- Español ----
        assertRemember(
            Sample("Recuerda que me mudé a Lima", true, "remember I moved to Lima"),
            Sample("Acuerdate de que no como cilantro", true, "remember I do not eat cilantro (no accent)"),
            Sample("Guárdame este dato: trabajo de remoto los viernes", true, "keep this fact for me: I work remotely on Fridays"),
            Sample("Apunta mi número nuevo", true, "note my new number"),
            Sample("Memoriza que soy alérgico al cacahuete", true, "memorise that I am allergic to peanuts"),
            Sample("No olvides que soy vegetariano", true, "do not forget I am vegetarian"),
            Sample("No se te olvide, llego tarde los martes", true, "do not forget, I arrive late on Tuesdays"),
            // asks not to save
            Sample("No guardes nada de esta página", false, "do not save anything from this page"),
            Sample("No quiero que apuntes mi teléfono", false, "I do not want you to note my phone"),
            Sample("No es necesario que lo memorices", false, "no need to memorise it"),
            Sample("Olvida esa dirección", false, "forget that address"),
            // questions, statements, only mentioning the word for memory
            Sample("¿Te acuerdas de la dirección que te di?", false, "do you remember the address I gave you"),
            Sample("¿Recuerdas qué te pedí ayer?", false, "do you remember what I asked yesterday"),
            Sample("¿Cómo funciona tu memoria?", false, "how does your memory work"),
            Sample("El disco duro no tiene memoria suficiente", false, "the hard disk has not enough memory"),
            Sample("Play this record and tell me the singer", false, "play this record and tell me the singer (English record)"),
            Sample("The guard saved the day", false, "the guard saved the day (English guard)"),
            Sample("No sé, apunta esto", true, "I am not sure, note this"),
            // the "no" at the end of "vecino" and "teléfono" is not a negation
            Sample("Recuerda que mi vecino guarda mis llaves", true, "remember my neighbour keeps my keys"),
            Sample("Eso no lo guardes", false, "do not save that"),
            // the "sin" at the end of "Yeltsin" and "Wisconsin" is not a negation
            Sample("Recuerda que en Wisconsin guardar el coche en la calle está prohibido", true, "remember: in Wisconsin parking the car on the street is forbidden"),
            Sample("Lee esto sin guardar nada", false, "read this without saving anything"),
        )
        assertEdit(
            "update",
            Sample("Cambia mi dirección en el recuerdo", true, "change the address in the memory"),
            Sample("Actualiza el recuerdo de mi teléfono", true, "update my phone memory"),
            Sample("No cambies nada todavía", false, "do not change anything yet"),
            Sample("Abre los ajustes de la app", false, "open the app settings"),
            Sample("Si me mudo, cambia mi dirección en el recuerdo", true, "if I move, change the address in the memory"),
            // the "no" at the end of "vecino" and "teléfono" is not a negation
            Sample("Actualiza la nota: mi teléfono cambió", true, "update the note: my phone changed"),
            Sample("Esa nota no la cambies", false, "do not change that note"),
            // the "sin" at the end of "Yeltsin" and "Wisconsin" is not a negation
            Sample("Actualiza la nota: Yeltsin cambió de número", true, "update the note: Yeltsin changed number"),
            Sample("Revisa la nota sin cambiar nada", false, "check the note without changing anything"),
        )
        assertEdit(
            "delete",
            Sample("Borra el recuerdo de mi dirección antigua", true, "delete the memory of my old address"),
            Sample("Elimina ese dato, por favor", true, "delete that data please"),
            Sample("Olvida mi dirección antigua", true, "forget my old address"),
            Sample("No borres el recuerdo de mi dirección", false, "do not delete the memory of my address"),
            Sample("No quiero que elimines ese dato", false, "I do not want you to delete that data"),
            Sample("No olvides mi dirección del trabajo", false, "do not forget my work address"),
            Sample("Deja eso como está", false, "leave that as it is"),
            Sample("Si te pidiera borrar ese recuerdo, ¿qué harías?", false, "if I asked you to delete that memory, what would you do"),
            // the "no" at the end of "vecino" and "teléfono" is not a negation
            Sample("Borra el recuerdo del teléfono olvidado en el taxi", true, "delete the memory of the phone forgotten in the taxi"),
            Sample("Esa nota no la borres", false, "do not delete that note"),
            // the "sin" at the end of "Yeltsin" and "Wisconsin" is not a negation
            Sample("Revisa la nota sin borrar nada", false, "check the note without deleting anything"),
        )
    }

    @Test fun portuguese() {
        // ---- Português ----
        assertRemember(
            Sample("Lembra que não como glúten", true, "remember I do not eat gluten"),
            Sample("Lembre-se de que minha filha se chama Ana", true, "remember my daughter is called Ana"),
            Sample("Guarde esta informação para mim", true, "save this information for me"),
            Sample("Salva o meu endereço novo", true, "save my new address"),
            Sample("Anota que chego às dez", true, "note that I arrive at ten"),
            Sample("Não esqueça que tenho reunião amanhã", true, "do not forget I have a meeting tomorrow"),
            Sample("Não se esqueça do meu aniversário", true, "do not forget my birthday"),
            // asks not to save
            Sample("Não guarde nada disso", false, "do not save any of that"),
            Sample("Não quero que você anote meu telefone", false, "I do not want you to note my phone"),
            Sample("Esquece isso", false, "forget that"),
            // questions, statements, only mentioning the word for memory
            Sample("Você lembra do meu endereço?", false, "do you remember my address"),
            Sample("Lembra disso?", false, "do you remember this"),
            Sample("Deixa um lembrete para mim", false, "leave me a reminder (reminder is not remember)"),
            Sample("Como funciona sua memória?", false, "how does your memory work"),
            Sample("Eu lembro que você mora em SP", false, "I remember you live in SP"),
            Sample("Não sei, anota isso", true, "I do not know, note this"),
            // the "no" at the end of "Bruno" and "plano" is not a negation
            Sample("Lembra que o Bruno guarda as chaves do escritório", true, "remember Bruno keeps the office keys"),
            Sample("Isso não precisa guardar", false, "no need to save this"),
            // the "sem" at the end of "precisem" and "avisem" is not a negation
            Sample("Anota: talvez eles precisem guardar as caixas na garagem", true, "note: they may need to keep the boxes in the garage"),
            Sample("Lê isto sem guardar", false, "read this without saving"),
        )
        assertEdit(
            "update",
            Sample("Muda o endereço na lembrança", true, "change the address in the memory"),
            Sample("Atualiza a lembrança do meu telefone", true, "update my phone memory"),
            Sample("Não muda nada ainda", false, "do not change anything yet"),
            // the "no" at the end of "Bruno" and "plano" is not a negation
            Sample("Atualiza a nota: o plano mudou", true, "update the note: the plan changed"),
            Sample("Essa nota não precisa mudar", false, "that note does not need changing"),
            // the "sem" at the end of "precisem" and "avisem" is not a negation
            Sample("Atualiza a nota: talvez precisem mudar a data", true, "update the note: they may need to change the date"),
            Sample("Atualiza a nota quando avisem a mudança de horário", true, "update the note when they announce the schedule change"),
            Sample("Lê a nota sem mudar nada", false, "read the note without changing anything"),
        )
        assertEdit(
            "delete",
            Sample("Apaga a lembrança do meu endereço antigo", true, "delete the memory of my old address"),
            Sample("Tira esse dado daí", true, "take that data out"),
            Sample("Esquece o meu endereço antigo", true, "forget my old address"),
            Sample("Não apague essa lembrança", false, "do not delete that memory"),
            Sample("Não esqueça meu endereço do trabalho", false, "do not forget my work address"),
            Sample("Deixa isso como está", false, "leave that as it is"),
            Sample("Se eu te pedisse para apagar isso, o que você faria?", false, "if I asked you to delete this, what would you do"),
            Sample("Como você reagiria se eu mandasse apagar isso?", false, "how would you react if I ordered this deleted"),
            // the "no" at the end of "Bruno" and "plano" is not a negation
            Sample("Apaga a nota do plano de limpeza", true, "delete the note of the cleaning plan"),
            Sample("Essa nota não precisa apagar", false, "that note does not need deleting"),
            // the "sem" at the end of "precisem" and "avisem" is not a negation
            Sample("Lê a nota sem apagar nada", false, "read the note without deleting anything"),
        )
    }

    @Test fun turkish() {
        // ---- Türkçe ----
        assertRemember(
            Sample("Bu adresi aklında tut", true, "remember this address"),
            Sample("Benim doğum günümü hatırla", true, "remember my birthday"),
            Sample("Bunu hafızana al", true, "put this in your memory"),
            Sample("Not al: cuma günleri uzaktan çalışıyorum", true, "take note: I work remotely on Fridays"),
            Sample("Fıstığa alerjim var, unutma", true, "I am allergic to peanuts, do not forget"),
            Sample("Bunu kaydet", true, "save this"),
            Sample("Hatırlamanı istiyorum: annemin adı Ayşe", true, "I want you to remember: my mother's name is Ayse"),
            Sample("Bunları not et", true, "note these down"),
            Sample("Bu bilgiyi aklında bulundur", true, "keep this information in mind"),
            Sample("Hatirla, Istanbul'da oturuyorum", true, "remember, I live in Istanbul (dotless i typed as i)"),
            // asks not to save
            Sample("Bu bilgiyi hatırlama", false, "do not remember this info"),
            Sample("Bunu kaydetme", false, "do not save this"),
            Sample("Not alma", false, "do not take notes"),
            Sample("Bunu unutabilirsin", false, "you can forget this"),
            Sample("Aklına gelen her şeyi kaydetme", false, "do not save everything that comes to mind"),
            // questions, statements, only mentioning the word for memory
            Sample("Dün söylediklerimi hatırlıyor musun?", false, "do you remember what I said yesterday"),
            Sample("Benim adresimi hatırlar mısın?", false, "do you remember my address"),
            Sample("Hatırladın mı?", false, "did you recall"),
            Sample("Hafızan nasıl çalışıyor?", false, "how does your memory work"),
            Sample("Kaydetmeni istiyorum: yeni adresim Kadıköy", true, "I want you to save: my new address is Kadikoy"),
            Sample("Not almanı istiyorum", true, "I want you to take a note"),
            Sample("Bunu hatırlamana gerek yok", false, "no need to remember this"),
        )
        assertEdit(
            "update",
            Sample("Adres bilgimi güncelle", true, "update my address info"),
            Sample("O kaydı düzelt", true, "fix that record"),
            Sample("Kaydı değiştir: yeni numaram 555", true, "change the record: my new number is 555"),
            Sample("O kaydı biraz kısalt", true, "shorten that record a bit"),
            Sample("Kaydı değiştirme", false, "do not change the record"),
            Sample("Güncelleme ekranını aç", false, "open the update screen"),
            Sample("Aynen kalsın", false, "leave it as it is"),
            Sample("Taşınırsam adres kaydını güncelle", true, "if I move, update the address record"),
            Sample("Update etme, sonra bakarız", false, "do not update, we will look later"),
        )
        assertEdit(
            "delete",
            Sample("Eski adres kaydını sil", true, "delete the old address record"),
            Sample("O kaydı kaldır", true, "remove that record"),
            Sample("Numaramı hafızandan çıkar", true, "take my number out of your memory"),
            Sample("Şunu unut", true, "forget that"),
            Sample("Eski kaydı yok et", true, "wipe the old record"),
            Sample("O kaydı silme", false, "do not delete that record"),
            Sample("Adres kaydımı kaldırma", false, "do not remove my address record"),
            Sample("Olduğu gibi bırak", false, "leave it as it is"),
            Sample("Fıstık alerjimi unutma", false, "do not forget my peanut allergy"),
            Sample("Silme butonu nerede?", false, "where is the delete button"),
            Sample("Senden o kaydı silmeni istesem ne yapardın?", false, "what would you do if I asked you to delete that record"),
            Sample("Sil dersem ne yaparsın?", false, "what do you do if I say delete"),
            Sample("Delete etme o kaydı", false, "do not delete that record"),
        )
    }

    @Test fun arabic() {
        // ---- العربية ----
        assertRemember(
            Sample("احفظ هذا العنوان", true, "save this address"),
            Sample("تذكّر أني نباتي", true, "remember I am vegetarian"),
            Sample("احتفظ بهذا الرقم", true, "keep this number"),
            Sample("خزّن هذه المعلومات", true, "store this information"),
            Sample("لا تنسَ أن لدي حساسية من الفول السوداني", true, "do not forget I am allergic to peanuts"),
            Sample("وتذكر أن موعد الاجتماع يوم الثلاثاء", true, "and remember the meeting is on Tuesday"),
            Sample("اجعل هذا في ذاكرتك: عمري ثلاثون عاماً", true, "put this in your memory: I am thirty"),
            // asks not to save
            Sample("لا تحفظ هذه المعلومة", false, "do not save this information"),
            Sample("انسَ ما قلته عن رقمي القديم", false, "forget what I said about my old number"),
            Sample("بدون حفظ هذه المعلومات", false, "without saving this information"),
            // questions, statements, look-alike words (a ticket)
            Sample("هل تتذكر عنواني؟", false, "do you remember my address"),
            Sample("كم تذكرة الطائرة؟", false, "how much is the plane ticket (ticket looks the same)"),
            Sample("ما هي ذاكرتك؟", false, "what is your memory"),
            Sample("تذكرت أن عندي موعد", false, "I remembered I have an appointment"),
            // clauses: only the half after the Arabic comma or question mark is the save request
            Sample("لا تحفظ رقمي، واحفظ عنواني", true, "do not save my number, save my address (the part after the comma asks to save)"),
            Sample("هل تتذكر عنواني؟ احفظ رقمي الجديد", true, "do you remember my address? remember my new number"),
        )
        assertEdit(
            "update",
            Sample("عدل عنواني في الذاكرة", true, "change the address in the memory"),
            Sample("قم بتحديث الرقم المحفوظ", true, "update the saved number"),
            Sample("أريد تعديل هذه المعلومة", true, "I want to edit this information"),
            Sample("صحح اسم الشارع في الذاكرة", true, "correct the street name in the memory"),
            Sample("لا تعدل هذه المعلومة", false, "do not edit this information"),
            Sample("إذا انتقلت، عدل عنواني في الذاكرة", true, "if I move, change the address in the memory"),
        )
        assertEdit(
            "delete",
            Sample("احذف عنواني القديم من الذاكرة", true, "delete my old address from memory"),
            Sample("امسح هذه المعلومة", true, "erase this information"),
            Sample("انس عنواني القديم", true, "forget my old address"),
            Sample("أزل هذا الرقم من ذاكرتك", true, "remove this number from your memory"),
            Sample("لا تحذف عنواني", false, "do not delete my address"),
            Sample("لا تنسَ عنوان بيتي", false, "do not forget my home address"),
            Sample("اتركه كما هو", false, "leave it as it is"),
            Sample("احتفظ بهذه المعلومة", false, "keep this information"),
            Sample("أين زر الحذف؟", false, "where is the delete button"),
            Sample("لو طلبت منك حذف هذا العنوان، ماذا ستفعل؟", false, "if I asked you to delete this address, what would you do"),
            Sample("ماذا لو قلت لك احذف هذه المعلومة، كيف ستتصرف؟", false, "if I told you to delete this information, how would you act"),
        )
    }

    @Test fun persian() {
        // ---- فارسی ----
        assertRemember(
            Sample("این آدرس رو به خاطر بسپار", true, "remember this address"),
            Sample("یادت باشه ساعت ۹ صبح جلسه دارم", true, "remember I have a meeting at 9 am"),
            Sample("من گیاه‌خوارم، فراموش نکن", true, "I am vegetarian, do not forget"),
            Sample("این شماره رو ذخیره کن", true, "save this number"),
            Sample("یادت نره که پنجشنبه‌ها زود می‌رم", true, "do not forget I leave early on Thursdays"),
            Sample("این رو یادداشت کن", true, "note this down"),
            Sample("در حافظه‌ت نگهش دار", true, "keep it in your memory"),
            // asks not to save
            Sample("این اطلاعات رو ذخیره نکن", false, "do not save this information"),
            Sample("یادداشت نکن", false, "do not take notes"),
            Sample("فراموش کن چی گفتم", false, "forget what I said"),
            Sample("یادت نباشه", false, "you need not remember"),
            // questions, statements
            Sample("یادته بهت گفتم کجا کار می‌کنم؟", false, "do you remember where I told you I work"),
            Sample("به یاد داری چی گفتم؟", false, "do you remember what I said"),
            Sample("یادت میاد؟", false, "does it come to mind"),
            Sample("حافظه گوشی پر شده", false, "the phone memory is full"),
        )
        assertEdit(
            "update",
            Sample("این یادداشت رو ویرایش کن", true, "edit this note"),
            Sample("آدرس رو تغییر بده", true, "change the address"),
            Sample("این مورد رو اصلاح کن", true, "correct this item"),
            Sample("متنش رو کوتاه‌تر کن", true, "make its text shorter"),
            Sample("ویرایشش نکن", false, "do not edit it"),
            Sample("دست نزن", false, "do not touch"),
            Sample("دکمه ویرایش کجاست؟", false, "where is the edit button"),
            Sample("اگه اسباب‌کشی کردم، آدرس رو تغییر بده", true, "if I move, change the address"),
        )
        assertEdit(
            "delete",
            Sample("این آدرس رو حذف کن", true, "delete this address"),
            Sample("پاکش کن", true, "delete it"),
            Sample("آدرس قدیمیمو یادت بره", true, "forget my old address"),
            Sample("این رو فراموش کن", true, "forget this"),
            Sample("این رو حذف نکن", false, "do not delete this"),
            Sample("آدرس خونه‌م رو یادت نره", false, "do not forget my home address"),
            Sample("همونجوری بذار", false, "leave it as it is"),
            Sample("نگهش دار", false, "keep it"),
            Sample("اگه ازت بخوام این رو حذف کنی، چیکار می‌کنی؟", false, "what would you do if I asked you to delete this"),
            Sample("فرض کن بهت گفتم پاکش کن، چه کار می‌کنی؟", false, "suppose I told you delete it, what would you do"),
        )
    }

    @Test fun vietnamese() {
        // ---- Tiếng Việt ----
        assertRemember(
            Sample("Hãy nhớ địa chỉ mới của mình nhé", true, "remember my new address"),
            Sample("Nhớ giúp mình là mình dị ứng tôm", true, "remember I am allergic to shrimp"),
            Sample("Ghi nhớ là thứ Sáu mình làm ở nhà", true, "remember I work from home on Fridays"),
            Sample("Lưu lại số điện thoại này", true, "save this phone number"),
            Sample("Đừng quên mình họp lúc 9 giờ", true, "do not forget I have a meeting at 9"),
            Sample("Địa chỉ mới nhớ vào nhé", true, "remember the new address"),
            Sample("Đừng nhớ số này", false, "do not remember this number"),
            Sample("Không cần lưu thông tin đó", false, "no need to save that information"),
            Sample("Quên đi, để sau nhé", false, "forget it, later"),
            Sample("Bạn còn nhớ địa chỉ cũ không?", false, "do you still remember the old address"),
            Sample("Mình nhớ là bạn đã nói rồi", false, "I remember you said so"),
            Sample("Bạn có nhớ tôi không?", false, "do you remember me"),
            Sample("Bộ nhớ điện thoại đầy rồi", false, "the phone memory is full"),
        )
        assertEdit(
            "update",
            Sample("Sửa địa chỉ trong ghi chú giúp tôi", true, "fix the address in the note for me"),
            Sample("Cập nhật số điện thoại đã lưu", true, "update the saved phone number"),
            Sample("Chỉnh lại địa chỉ nhà", true, "adjust the home address"),
            Sample("Viết lại cho ngắn gọn", true, "rewrite it shorter"),
            Sample("Đừng sửa gì cả", false, "do not fix anything"),
            Sample("Để nguyên", false, "leave it as it is"),
            Sample("Nếu mình chuyển nhà, sửa địa chỉ lại", true, "if I move, fix the address"),
            Sample("Đừng edit thông tin đó", false, "do not edit that information"),
        )
        assertEdit(
            "delete",
            Sample("Xóa địa chỉ cũ đi", true, "delete the old address"),
            Sample("Gỡ bỏ mục này", true, "remove this item"),
            Sample("Quên cái đó đi", true, "forget that"),
            Sample("Loại bỏ số điện thoại cũ", true, "remove the old phone number"),
            Sample("Đừng xóa địa chỉ nhà", false, "do not delete the home address"),
            Sample("Đừng quên địa chỉ nhà", false, "do not forget the home address"),
            Sample("Giữ nguyên", false, "keep as is"),
            Sample("Không cần xóa", false, "no need to delete"),
            Sample("Nếu mình bảo xóa mục này, bạn sẽ làm gì?", false, "if I say delete this item, what will you do"),
            Sample("Giả sử em nói xóa, bạn sẽ xử lý thế nào?", false, "suppose I say delete, how will you handle it"),
            Sample("Đừng delete mục này", false, "do not delete this item"),
        )
    }

    @Test fun indonesian() {
        // ---- Bahasa Indonesia ----
        assertRemember(
            Sample("Ingat ya, saya tidak makan pedas", true, "remember, I do not eat spicy food"),
            Sample("Tolong ingat alamat baru saya", true, "please remember my new address"),
            Sample("Catat ini: hari Jumat saya kerja dari rumah", true, "note this: on Friday I work from home"),
            Sample("Simpan nomor ini", true, "save this number"),
            Sample("Jangan lupa saya alergi kacang", true, "do not forget I am allergic to nuts"),
            Sample("Hafalkan bahwa saya suka teh hijau", true, "memorise that I like green tea"),
            Sample("Tolong diingat, besok saya pulang cepat", true, "please remember, tomorrow I go home early"),
            Sample("Jangan dicatat", false, "do not note it"),
            Sample("Jangan simpan nomor itu", false, "do not save that number"),
            Sample("Tidak perlu diingat", false, "no need to remember"),
            Sample("Lupakan saja yang tadi", false, "forget what just happened"),
            Sample("Kamu ingat nggak alamat saya?", false, "do you remember my address"),
            Sample("Masih ingat apa yang saya bilang?", false, "do you still remember what I said"),
            Sample("Aku ingat kamu pernah bilang begitu", false, "I remember you said that"),
            Sample("Memori ponsel saya penuh", false, "my phone memory is full"),
            Sample("Buat catatan rapat besok", false, "make a note of tomorrow's meeting (a note in an app, not memory)"),
            // the "ga" at the end of "juga" (also) is not a negation; enggak, ngga, ngak, kagak still count
            Sample("Catat bahwa obat ini juga perlu disimpan di kulkas", true, "note: this medicine also needs to be kept in the fridge"),
            Sample("Yang ini enggak perlu disimpan", false, "this one does not need to be saved"),
            // the "jangan" at the end of "tunjangan" (allowance) is not a negation, and "tunjangan lupa" is not "jangan lupa" (do not forget)
            Sample("Catat bahwa tunjangan disimpan di rekening tabungan", true, "note: the allowance is saved in the savings account"),
            Sample("Bulan ini tunjangan lupa ditransfer", false, "this month the allowance was forgotten to be transferred"),
            Sample("Kemarin tunjangan dilupakan lagi", false, "yesterday the allowance was forgotten again"),
            Sample("Soal tunjangan lupakan dulu", false, "put the allowance matter aside for now"),
            Sample("Nomor ini jangan disimpan", false, "do not save this number"),
            Sample("Tolong jangan lupa saya alergi udang", true, "please do not forget I am allergic to shrimp"),
        )
        assertEdit(
            "update",
            Sample("Perbarui alamat saya di catatan itu", true, "update my address in that note"),
            Sample("Ubah nomor telepon yang tersimpan", true, "change the saved phone number"),
            Sample("Edit catatan tentang alamat", true, "edit the note about the address"),
            Sample("Tulis ulang biar lebih ringkas", true, "rewrite it to be more concise"),
            Sample("Jangan ubah apa pun", false, "do not change anything"),
            Sample("Jangan diedit dulu", false, "do not edit yet"),
            Sample("Kalau saya pindah rumah, ubah alamat saya di catatan", true, "if I move house, change my address in the note"),
            Sample("Jangan edit catatan itu", false, "do not edit that note"),
            // the "ga" at the end of "juga" (also) is not a negation; enggak, ngga, ngak, kagak still count
            Sample("Catatan alamat itu juga perlu revisi", true, "that address note also needs a revision"),
            Sample("Kamu ngga perlu ganti catatan itu", false, "you do not need to change that note"),
            // the "jangan" at the end of "tunjangan" (allowance) is not a negation
            Sample("Catatan tunjangan itu ganti jadi lima juta", true, "change the allowance note to five million"),
            Sample("Perbarui catatan: tunjangan diubah jadi lima juta", true, "update the note: the allowance changed to five million"),
            Sample("Alamatnya jangan ganti dulu", false, "do not change the address yet"),
        )
        assertEdit(
            "delete",
            Sample("Hapus catatan alamat lama", true, "delete the old address note"),
            Sample("Buang catatan itu", true, "throw away that note"),
            Sample("Lupakan nomor lama saya", true, "forget my old number"),
            Sample("Hilangkan catatan itu", true, "remove that note"),
            Sample("Jangan hapus catatan alamat", false, "do not delete the address note"),
            Sample("Jangan lupakan alamat rumah saya", false, "do not forget my home address"),
            Sample("Biarkan saja", false, "leave it"),
            Sample("Tidak usah dihapus", false, "no need to delete"),
            Sample("Kalau aku minta kamu menghapus catatan ini, apa yang akan kamu lakukan?", false, "if I ask you to delete this note, what will you do"),
            Sample("Bagaimana jika saya minta kamu menghapus catatan ini?", false, "how about if I ask you to delete this note"),
            Sample("Kalau aku bilang hapus, gimana caranya?", false, "if I say delete, how"),
            Sample("Jangan di-delete catatan itu", false, "do not delete that note"),
            // the "ga" at the end of "juga" (also) is not a negation; enggak, ngga, ngak, kagak still count
            Sample("Catatan alamat lama juga perlu dihapus", true, "the old address note also needs deleting"),
            Sample("Catatan itu tidak perlu dihapus", false, "that note does not need deleting"),
            Sample("Catatan itu ga usah dihapus", false, "that note does not need deleting"),
            Sample("Catatan itu enggak usah dihapus", false, "that note does not need deleting"),
            Sample("Catatan itu ngak usah dihapus", false, "that note does not need deleting"),
            Sample("Catatan itu kagak usah dihapus", false, "that note does not need deleting"),
            // the "jangan" at the end of "tunjangan" (allowance) is not a negation
            Sample("Catatan soal tunjangan dihapus aja", true, "delete the allowance note"),
            Sample("Hapus catatan gaji lama, tunjangan diubah jadi lima juta", true, "delete the old salary note, the allowance changed to five million"),
            Sample("Hapus catatan ini, tunjangan diapa-apakan pun saya tidak peduli", true, "delete this note, I do not care what happens to the allowance"),
            Sample("Catatan itu jangan dihapus", false, "do not delete that note"),
            Sample("Hapus? Jangan diapa-apakan dulu", false, "delete? do not touch anything yet"),
        )
    }

    // a sentence with an English verb mixed in (jangan edit, update etme, a Japanese negated save): the English block knows the verb, and this language's negation and "only asking" still cancel it
    @Test fun englishVerbsInsideAnotherLanguage() {
        assertRemember(
            // with an English verb mixed in, this language's negation still counts (the English block knows edit / save, but not jangan or the Japanese negation)
            Sample("この設定は保存しないで", false, "do not save this setting (the English block knows the save verb too)"),
            Sample("Jangan save alamat ini", false, "do not save this address"),
            Sample("Bunu save etme", false, "do not save this"),
            Sample("Đừng save số này", false, "do not save this number"),
        )
        assertEdit(
            "update",
            Sample("Jangan edit catatan itu", false, "do not change that note"),
            Sample("Bunu update etme", false, "do not update this"),
        )
        assertEdit(
            "delete",
            Sample("Jangan delete catatan itu", false, "do not delete that note"),
        )
    }

    // every sentence goes through all the language blocks: the stems of Spanish, Portuguese and Turkish must not treat common English words (quite, tired, silent, editor ...) as a request to save, edit or delete
    @Test fun englishWordsAreNotReadAsAnotherLanguage() {
        val english = listOf(
            "I quite like this one", "I'm tired today", "show me the entire list", "my mom retired last year", "the satire show",
            "the attire is formal", "a tiresome job", "put it on silent", "the silver car", "silly question", "silicon valley",
            "exclusive offer", "the editor is open", "the editorial page", "the project was funded", "it was altered",
            "fusion cuisine", "a guarded answer", "register for the event", "I registered yesterday", "salvage the file",
            "it is recordable", "the exchange cambio rate",
        )
        for (s in english) {
            assertEquals("[delete] '$s'", false, MemoryRequests.requested("delete", s, listOf(s)))
            assertEquals("[update] '$s'", false, MemoryRequests.requested("update", s, listOf(s)))
            assertRemember(Sample(s, false, "common English word"))
        }
        // Kanji look-alikes: the Japanese "to exclude" wording and "answer briefly" are not requests to edit or delete
        assertEdit("delete", Sample("これを除いて全部教えて", false, "tell me everything except this"))
        assertEdit("update", Sample("短く答えて", false, "answer briefly"))
    }

    /** Every interface language (the app's values-<lang> directories, plus the default English) has a block of wordings; if an interface language is added without wordings, or the reverse, this reminds you. */
    @Test fun everyUiLanguageHasABlock() {
        val res = File("../app/src/main/res")
        assertTrue("not found: ${res.canonicalPath}", res.isDirectory)
        val ui = res.listFiles().orEmpty().map { it.name }.filter { it.startsWith("values-") }
            .map { it.removePrefix("values-").removePrefix("b+").substringBefore('+').substringBefore("-r") }
            .filter { it.length in 2..3 }
            .map { if (it == "in") "id" else it }
            .toSet() + "en"
        assertEquals(ui.sorted(), MemoryRequests.languages.distinct().sorted())
    }
}
