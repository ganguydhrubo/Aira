package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.R

/** The phone app supplies the label. Exact aliases avoid treating names or button text as a category. */
enum class IncomingCallType(val title: Int, private vararg val labels: String) {
    TAKEOUT(R.string.calls_type_takeout, "Takeout", "Takeaway", "Food delivery", "Food courier", "Delivery rider", "Meal delivery"),
    PARCEL(R.string.calls_type_parcel, "Parcel", "Courier", "Parcel delivery", "Package delivery", "Express delivery", "Delivery courier"),
    DELIVERY(R.string.calls_type_delivery, "Delivery", "Logistics", "Delivery service", "Courier or takeout", "Courier/takeout", "Courier / takeout", "Delivery"),
    SALES(R.string.calls_type_sales, "Sales", "Sales call", "Advertising", "Advertisement", "Telemarketing", "Telemarketer", "Marketing", "Marketing call", "Promotion"),
    BROKER(R.string.calls_type_broker, "Real estate agent", "Real estate agency", "Realtor", "Property agent", "Property agency", "Broker"),
    FINANCIAL_SALES(R.string.calls_type_financial_sales, "Insurance sales", "Financial sales", "Investment sales", "Insurance and finance"),
    SPAM(R.string.calls_type_spam, "Nuisance", "Nuisance call", "Spam", "Spam call", "Suspected spam"),
    FRAUD(R.string.calls_type_fraud, "Scam", "Scam call", "Fraud", "Fraud call", "Phishing", "Phishing call"),
    HIGH_RISK(R.string.calls_type_high_risk, "High risk", "High-risk", "High risk call", "High-risk call"),
    BUSINESS(R.string.calls_type_business, "Bank", "Bank customer service", "Bank service", "Carrier", "Carrier customer service", "Carrier service", "Customer service", "Customer service hotline", "Customer service call", "Business", "Business call", "Company call", "Company number"),
    TRANSPORT(R.string.calls_type_transport, "Taxi", "Ride hailing", "Ride-hailing", "Rideshare");

    companion object {
        private val byLabel = entries.flatMap { type -> type.labels.map { it.lowercase() to type } }.toMap()
        private const val MARK_WORDS = "marked|flagged|reported|tagged|labeled|labelled"
        private const val count = "[0-9]{1,5}(?: users?| people| times)?"
        private val prefix = Regex("^(?:(?:(?:this )?number )?(?:(?:was |has been |is )?(?:$MARK_WORDS))(?: by $count)?(?: as)?|$count (?:$MARK_WORDS)(?: as)?|(?:number|caller) (?:tag|mark))\\s*:?\\s*", RegexOption.IGNORE_CASE)
        private val suffix = Regex("\\s*(?:\\(\\s*(?:$count (?:$MARK_WORDS)|[^()]{1,10}(?:marks?|flags?|reports?|tags?))\\s*\\)|$count (?:$MARK_WORDS))$", RegexOption.IGNORE_CASE)
        private val bareSource = Regex("\\s*\\([^()]{1,10}\\)$")
        private val markContext = Regex(MARK_WORDS, RegexOption.IGNORE_CASE)

        internal fun fromLabel(text: String, requireMark: Boolean = false): IncomingCallType? {
            if (text.length !in 2..80) return null
            val raw = text.trim()
            var word = raw.replaceFirst(prefix, "")
            repeat(2) {
                word = word.replaceFirst(suffix, "").trim()
                // Once it is clear this is a mark context, a trailing bracket is treated as a source credit and stripped too (no specific source is named)
                if (word.contains(markContext)) word = word.replaceFirst(bareSource, "").trim()
            }
            if (requireMark && word == raw) return null
            word = word.removeSurrounding("“", "”").removeSurrounding("\"").trim().lowercase()
                .removePrefix("suspected ").removePrefix("possible ").trim()
            return byLabel[word]
        }
    }
}

/** Evidence belongs to one Telecom Call. Disagreement for that call is sticky until it ends. */
internal class IncomingTypeEvidence {
    private var key: String? = null
    private val types = mutableSetOf<IncomingCallType>()

    fun accept(number: String?, displayedNumbers: Set<String>, labels: Set<IncomingCallType>): Boolean {
        val current = CallPolicy.incomingMatchKey(number) ?: return false
        if (displayedNumbers.singleOrNull() != current || labels.isEmpty()) return false
        if (key != null && key != current) return false
        key = current
        return types.addAll(labels)
    }

    fun typeFor(number: String?): IncomingCallType? =
        types.singleOrNull()?.takeIf { key == CallPolicy.incomingMatchKey(number) }
}
