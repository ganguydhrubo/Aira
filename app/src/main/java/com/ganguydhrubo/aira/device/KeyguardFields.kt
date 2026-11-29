package com.ganguydhrubo.aira.device

import com.ganguydhrubo.aira.core.device.CredentialKind

/**
 * General rule: only input fields in SystemUI that carry the password flag are accepted; edit fields are told apart by input type into PIN (numeric) and password (non-numeric).
 * The PIN field of the stock Android lock screen is drawn by itself (`pinEntry` / `PasswordTextView`) and does not declare editable, so it is let through only by this group of stock names.
 * When an edit field does not declare an input type (TYPE_NULL, the page draws the keyboard itself), look at whether the same window has a complete set of digit keys 0-9: if so it is a PIN page, if not it counts as a password page.
 * Other non-editable controls and SIM PIN are never accepted, and when it cannot be sure it does not type.
 */
internal object KeyguardFields {
    fun matches(kind: CredentialKind, id: String, className: String, password: Boolean, editable: Boolean, numeric: Boolean,
        untyped: Boolean = false, digitPad: Boolean = false): Boolean {
        if (!password || !id.startsWith("com.android.systemui:id/") || "sim" in id.lowercase()) return false
        val pinView = id == "com.android.systemui:id/pinEntry" &&
            (className == "com.android.keyguard.PasswordTextView" || untyped && digitPad)
        val pinField = numeric || untyped && digitPad
        return when (kind) {
            CredentialKind.Pin -> pinView || editable && pinField
            CredentialKind.Password -> editable && !pinField
        }
    }

    /** Returns the digit when the control's text or description is a single digit (may carry letter hints, such as "2 ABC"), used to recognise the keys of a numeric keypad. */
    fun digitKey(text: String?, description: String?): Char? =
        listOfNotNull(text, description).firstNotNullOfOrNull { s ->
            s.trim().takeIf { it.isNotEmpty() && it[0] in '0'..'9' && (it.length == 1 || !it[1].isLetterOrDigit()) }?.get(0)
        }

    /** It counts as a numeric keypad only when there are keys for all of 0-9. */
    fun isDigitPad(keys: Set<Char>): Boolean = ('0'..'9').all { it in keys }
}
