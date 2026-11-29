package com.ganguydhrubo.aira.core.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnTextTest {
    private fun auth(s: String) = LearnText.authCode(LearnText.nfkc(s))

    @Test fun loginCodesUnderOtherNamesAreCaught() {
        listOf(
            "Login code 482913", "login code:482913", "your login code is 4829",
            "482913 is your login code", "authorization code A-482913", "confirmation code 482 913",
            "login code ٤٨٢٩١٣", "Login code: 482913",
            "contraseña: abc12345", "パスワード: hunter2x", "비밀번호 1234", "senha 482913", "пароль qwerty12",
            "\u8a8d\u8a3c\u30b3\u30fc\u30c9 482913", "인증번호 482913", "인증 코드: 482913",
            "código de verificación: 482913", "Código de verificação 482913",
            "Код подтверждения: 482913", "Kode verifikasi 482913", "رمز التحقق 482913", "کد تایید ۴۸۲۹۱۳",
        ).forEach { assertTrue(it, auth(it)) }
    }

    @Test fun aBareEnglishCodeIsCaughtUnlessTheWordBeforeSaysOtherwise() {
        listOf(
            "Login code: 482913", "Your code is 482913", "Your Example ID Code is: 482913", "sign-in code 482913",
            "Your chat code: 482-913", "482913 is your login code", "482913 is your Example verification code",
            "code 482913", "Code: 4829", "code is 4829",
        ).forEach { assertTrue(it, auth(it)) }
        listOf(
            "zip code 10001", "Postal code: 100080", "error code 5001", "QR code 1234", "promo code 2024",
            "code review 2026", "barcode 12345678", "decode 12345", "10001 is your zip code",
            // four digits separated only by a space are mostly a year
            "Advent of Code 2026", "Summer of Code 2026", "Code 2026 conference", "the code issue 12345",
        ).forEach { assertFalse(it, auth(it)) }
    }

    @Test fun codesThatAreNotCredentialsAndOrdinaryNumbersStay() {
        listOf(
            "Pickup code 482913", "Voucher code 482913", "Invite code 482913", "Scan the QR code for 5000 points", "Postcode 100080", "Page number 1024",
            "Credited 3500 INR", "Order shipped in November 2026", "Error code 5001", "Phone number 4829", "Login code sent, valid for 5 minutes",
            "Pier 2026 sailings", "contraseña nueva enviada", "senha incorreta", "パスワード reset", "Password updated",
            // a number in the sentence after the word for password is not a password
            "senha alterada em 12 de novembro", "contraseña cambiada el 12 de noviembre", "kata sandi diubah pada 12 November",
        ).forEach { assertFalse(it, auth(it)) }
    }

    private fun mask(s: String) = LearnText.maskLinksAndLongNumbers(s, LearnTuning.NOTE_DIGIT_RUN_MAX)

    @Test fun datesTimesAndAmountsAreNotTakenForASplitNumber() {
        listOf(
            "2026-11-12 meeting", "2026-11-12 15:30 meeting", "2026-11-12 15 sharp meeting", "11-12 to 11-15 trip", "Score 3-2",
            "Delivery between 10-12 hrs", "Credited 1 200 INR", "2026-11-12 2026-11-15 two days", "2026-1-5 to 2026-1-9",
            "Scores 3-2 1-0 2-2 4-1 0-0", "Numbers 03 12 25 31 33 08 11", "11-12 15:30 to 16:00", "Block 3, unit 2, flat 1201",
            "Issue 12, November 2026", "100-200 INR, 3 items in total", "2026 11 12",
            // two groups make a range
            "Salary 15000-25000 INR", "10000-12000 steps", "10000 12000",
            // a date with the day first, other kinds of dash
            "12-11-2026 15:30 meeting", "5-1-2026 9:00", "2026–11–12 15:30", "2026‐11‐12 15 sharp",
        ).forEach {
            assertEquals(it, mask(it))
            assertFalse(it, LearnText.longDigits(LearnText.nfkc(it)))
        }
        // a six-digit group stays in a sentence (a name may not contain six digits in a row, that is the existing rule)
        assertEquals("Budget 100000-200000 INR", mask("Budget 100000-200000 INR"))
    }

    @Test fun aNumberWrittenInGroupsIsMaskedWhole() {
        assertEquals("Call back …", mask("Call back 138 1234 5678"))
        assertEquals("Call back … for Wang", mask("Call back 138-1234-5678 for Wang"))
        assertEquals("Landline …", mask("Landline 010-12345678")) // the last group is long enough by itself, so the area code is masked with it
        assertEquals("Card … charged", mask("Card 6222 0212 3456 7890 charged"))
        assertEquals("Support …", mask("Support 1-800-123-4567"))
        assertEquals("Call back …", mask("Call back ١٣٨ ١٢٣٤ ٥٦٧٨")) // digits of another script
        // the date stays, the number after it is still masked
        assertEquals("2026-11-12 call back …", mask("2026-11-12 call back 138 1234 5678"))
        assertEquals("2026-11-12 …", mask("2026-11-12 138 1234 5678"))
        listOf("138 1234 5678", "Wang 138-1234-5678", "010-12345678").forEach {
            assertTrue(it, LearnText.longDigits(LearnText.nfkc(it)))
        }
    }

    @Test fun moreDomainEndingsAreRecognised() {
        listOf("example.dev", "See campus.example.edu notice", "agency.gov/notice", "news.example.uk", "shop.example.tech/abc", "a.example.jp").forEach {
            assertTrue(it, LearnText.urlLike(LearnText.nfkc(it)))
            assertFalse(it, "example" in mask(it) || "agency" in mask(it))
        }
        assertEquals("Details at … and …", mask("Details at docs.example.dev/start and example.edu"))
    }

    @Test fun ordinaryNamesWithADotAreNotTakenForAddresses() {
        listOf(
            "Node.js", "Vue.js and Next.js", "README.md", "main.py", "v1.2.3", "Mr.Wang called", "Save 3.5 today", "10 a.m. meeting",
            "No.1 School", "e.g. Friday", "report.pdf", "build.gradle.kts", "example.devices", "foo.community",
            "ABC Co.Ltd", "XYZ Pte.Ltd", "Dr.Au", "Mr.Page", "Mr.Art",
        ).forEach {
            assertFalse(it, LearnText.urlLike(LearnText.nfkc(it)))
            assertEquals(it, mask(it))
        }
    }

    @Test fun theWholeGateStillIncludesTheMainFilter() {
        assertTrue(LearnText.sensitive("Verification code 482913"))
        assertTrue(LearnText.sensitive("Login code 482913"))
        assertFalse(LearnText.sensitive("Pickup code 482913"))
        assertFalse(LearnText.sensitive("Friday 15:30 meeting"))
    }
}
