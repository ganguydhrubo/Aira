package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SensitiveFilterTest {
    @Test fun passwordWithDigitsHit() {
        assertEquals("password", SensitiveFilter.hit("payment password is 123456"))
        assertNotNull(SensitiveFilter.hit("door access code: 8866"))
        assertNotNull(SensitiveFilter.hit("123456 is my password"))
        assertNull(SensitiveFilter.hit("the user forgot the password")) // keyword only, no digit/letter string
    }

    @Test fun verificationCodeHit() {
        assertNotNull(SensitiveFilter.hit("verification code 4821"))
        assertNotNull(SensitiveFilter.hit("credit card CVV is 1234"))
        assertNotNull(SensitiveFilter.hit("PIN: 0000"))
    }

    @Test fun idNumberHit() {
        assertEquals("id_number", SensitiveFilter.hit("my ID card 11010519491231002X"))
        assertEquals("id_number", SensitiveFilter.hit("ID number 440308199001011239"))
    }

    @Test fun idFormatWithBadDateOrCheckDigitNotId() {
        assertNotEquals("id_number", SensitiveFilter.hit("order 440308199001011234")) // wrong check digit
        assertNotEquals("id_number", SensitiveFilter.hit("order 110105194913310021")) // month 13
    }

    @Test fun fullWidthAndSpacedDigitsHit() {
        assertNotNull(SensitiveFilter.hit("password 1 2 3 4"))
        assertNotNull(SensitiveFilter.hit("payment password is \uFF11\uFF12\uFF13\uFF14\uFF15\uFF16"))
        assertEquals("id_number", SensitiveFilter.hit("ID card \uFF11\uFF11\uFF10\uFF11\uFF10\uFF15\uFF11\uFF19\uFF14\uFF19\uFF11\uFF12\uFF13\uFF11\uFF10\uFF10\uFF12\uFF38"))
    }

    @Test fun pinAndOtpNeedDigits() {
        assertNotNull(SensitiveFilter.hit("otp 552211"))
        assertNull(SensitiveFilter.hit("pin this note to the top"))
        assertNull(SensitiveFilter.hit("PIN: abcd"))
    }

    @Test fun luhnCardHit() {
        assertEquals("card_number", SensitiveFilter.hit("card 4111111111111111"))
        assertEquals("card_number", SensitiveFilter.hit("card 4111 1111 1111 1111"))
        assertEquals("card_number", SensitiveFilter.hit("card 6222020200112233446")) // 19 digits, passes Luhn
    }

    @Test fun nonLuhnLongNumberNotHit() {
        assertNull(SensitiveFilter.hit("order number 4111111111111112"))
    }

    @Test fun phoneAndAddressAllowed() {
        assertNull(SensitiveFilter.hit("my phone number 13800138000"))
        assertNull(SensitiveFilter.hit("send it to 100 Maple Street, Queens"))
        assertNull(SensitiveFilter.hit("the user's mom is saved as 'Mom' in the chat app, birthday 1960-05-01"))
        assertNull(SensitiveFilter.hit("the user pinned a note about the 2024 plan")) // pin must be a whole word
    }

    @Test fun apiKeyHit() {
        assertEquals("api_key", SensitiveFilter.hit("the key is sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2"))
    }

    @Test fun englishVariantsHit() {
        assertNotNull(SensitiveFilter.hit("my password is hunter2"))
        assertNotNull(SensitiveFilter.hit("Passcode: 7788"))
        assertNotNull(SensitiveFilter.hit("the verification code was 552211"))
        assertNotNull(SensitiveFilter.hit("security code 998"+"7"))
    }
}
