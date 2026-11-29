package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.agent.ReplyLanguage.JAPANESE
import com.ganguydhrubo.aira.core.agent.ReplyLanguage.KOREAN
import com.ganguydhrubo.aira.core.agent.ReplyLanguage.Mismatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyLanguageTest {
    private val latin = ReplyLanguage.Family("Latin script")
    private val english = "What Android version is this phone on, and how much storage is used?"

    // The opening sentence is English, then the whole rest drifts into another language (the labels read were not translated)
    private val drifted = """
        Done — I opened Settings and looked at both pages.

        **Android 버전: 14**
        - 기기: Phone X (모델 AB-1234), 시스템은 OEM OS 8.0, 보안 패치는 2024년 9월 1일입니다
        **저장 공간 사용 현황**
        - 사용 중 **250.53 GB / 512 GB**, 사용 가능 261.47 GB
        - 앱이 167.7 GB, 사진과 동영상이 40.2 GB를 차지합니다
        두 숫자가 서로 맞고, 저장 공간 페이지와 휴대폰 정보 페이지가 같은 내용을 보여 줍니다.
    """.trimIndent()

    @Test fun driftedAnswerToEnglishGoalMismatches() {
        assertEquals(Mismatch(KOREAN, latin), ReplyLanguage.mismatch(english, drifted))
    }

    @Test fun fullyForeignAnswerToEnglishGoalMismatches() {
        val answer = "설정을 열어서 확인했습니다. 안드로이드 버전은 14이고, 저장 공간은 전체 512 GB 중 250.53 GB를 사용 중이며 261.47 GB가 남아 있고, 두 페이지의 숫자가 서로 일치하며, 앱과 사진이 대부분의 공간을 차지합니다."
        assertEquals(Mismatch(KOREAN, latin), ReplyLanguage.mismatch(english, answer))
    }

    // English body, labels written as "translation (original)"
    @Test fun englishAnswerWithOriginalLabelsInParenthesesPasses() {
        val answer = """
            **Android version: 14**
            (from 휴대폰 정보 / About phone, where it lists Android 버전 14 and 보안 패치 2024-09-01)
            - 앱 (Apps): 167.7 GB
            - Storage used: 250.53 GB of 512 GB, with 261.47 GB free; the two pages agree with each other.
        """.trimIndent()
        assertNull(ReplyLanguage.mismatch(english, answer))
    }

    @Test fun englishAnswerQuotingManyForeignLabelsPasses() {
        val answer = "Open “설정”, then “휴대폰 정보” and tap “저장 공간”. The page titled “저장 공간 사용 현황” shows that " +
            "250.53 GB is used (사용 중) and 261.47 GB is free (남은 공간); the app list (앱 목록) takes most of it, " +
            "followed by photos (사진과 동영상) and the system (시스템 데이터)."
        assertNull(ReplyLanguage.mismatch(english, answer))
    }

    @Test fun foreignAnswerQuotingEnglishNamesToForeignGoalPasses() {
        val answer = "확인했습니다: Settings 에서 Wi-Fi 는 HomeNetwork 에 연결되어 있고, Bluetooth 는 꺼져 있으며, Google Play 에는 업데이트할 앱이 3개 있고, " +
            "Android System WebView 는 최신 버전이며 Chrome 도 업데이트가 필요하지 않습니다."
        assertNull(ReplyLanguage.mismatch("휴대폰의 네트워크와 앱 업데이트 상태를 확인해 줘", answer))
    }

    @Test fun answerListingOnlyForeignNamesPasses() {
        val answer = "Here are the apps on your home screen:\n- 카카오톡\n- 네이버\n- 쿠팡\n- 배달의민족\n- 토스\n- 멜론\n- 당근\n- 유튜브\n- 웹툰\n- 지도"
        assertNull(ReplyLanguage.mismatch("Which apps are on my home screen?", answer))
        assertNull(ReplyLanguage.mismatch("Which apps are on my home screen?", "Apps: 카카오톡\u3001네이버\u3001쿠팡\u3001배달의민족\u3001토스\u3001멜론\u3001당근\u3001유튜브\u3001웹툰"))
    }

    @Test fun shortAnswersNeverMismatch() {
        assertNull(ReplyLanguage.mismatch(english, "블루투스가 켜져 있습니다."))
        assertNull(ReplyLanguage.mismatch("블루투스가 켜져 있는지 봐 줘", "Bluetooth is on."))
    }

    @Test fun emptyOrTinyUserMessageNeverMismatches() {
        assertNull(ReplyLanguage.mismatch("", drifted))
        assertNull(ReplyLanguage.mismatch("  14  ", drifted))
    }

    @Test fun sameFamilyNeverMismatches() {
        assertNull(ReplyLanguage.mismatch("안드로이드 버전이 뭐야 저장 공간은 얼마나 썼어", drifted))
        val english = "I opened Settings and checked both pages: the phone runs Android 14, and 250.53 GB of 512 GB is used, " +
            "leaving 261.47 GB free. The numbers on the storage page match the ones on the about page."
        assertNull(ReplyLanguage.mismatch("What Android version is this phone on?", english))
    }

    @Test fun japaneseIsToldFromKoreanByKana() {
        val japanese = "せっていをひらいてかくにんしました アンドロイドのばーじょんは14で ストレージは250ぎがばいとつかわれています"
        assertEquals(JAPANESE, ReplyLanguage.units(japanese, skipNames = false).keys.single())
        // Japanese question, Korean answer: different language families
        assertEquals(Mismatch(KOREAN, JAPANESE), ReplyLanguage.mismatch("アンドロイドのバージョンをおしえてください", drifted.substringAfter("\n")))
        // Japanese question, Japanese answer
        assertNull(ReplyLanguage.mismatch("アンドロイドのバージョンをおしえてください", japanese))
        // English question, Japanese answer
        assertEquals(Mismatch(JAPANESE, latin), ReplyLanguage.mismatch(english, japanese))
    }

    @Test fun codeUrlsAndQuotesAreIgnored() {
        val stripped = ReplyLanguage.stripQuoted("보기 `설정 페이지` 와 https://예제.com/경로 그리고 “따옴표 안” \"큰따옴표\" \u300A책 이름\u300B \uFF08바깥\uFF08안쪽\uFF09 층\uFF09<태그>")
        assertEquals(setOf("보기", "와", "그리고"), stripped.split(Regex("\\s+")).filter(String::isNotBlank).toSet())
    }

    // Han characters and kana count by character, Latin by word; abbreviations and units with no lowercase letter do not count
    @Test fun unitsAreFairAcrossScripts() {
        assertEquals(mapOf(JAPANESE to 8), ReplyLanguage.units("ひらいてください", skipNames = false))
        assertEquals(mapOf(latin to 2), ReplyLanguage.units("Open Settings 512 GB OS", skipNames = false))
        assertEquals(mapOf(ReplyLanguage.KOREAN to 2), ReplyLanguage.units("설정 열기", skipNames = false))
    }
}
