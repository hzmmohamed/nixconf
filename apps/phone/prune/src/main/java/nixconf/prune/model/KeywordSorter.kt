package nixconf.prune.model

import java.text.Normalizer
import java.util.Locale

/**
 * Sorts a channel by keywords in its id, name, description and group, on the phone, in
 * English and Arabic. The id and name decide first, the description and group only when those
 * say nothing; a text matching both sides ("Order offers") or neither ("General") is Unsure.
 * peacelily's sort (AiSorter) refines this when it is reachable; this is the floor.
 */
object KeywordSorter {
    // Matched as whole words (Latin) or substrings (Arabic, whose words take prefixes such as
    // ال and و). Ids are split on _ - . and camelCase first.
    private val promo = listOf(
        "promo", "promos", "promotion", "promotions", "promotional", "offer", "offers", "deal", "deals",
        "discount", "discounts", "coupon", "coupons", "voucher", "vouchers", "sale", "sales", "marketing",
        "campaign", "campaigns", "advert", "advertising", "ads", "recommendation", "recommendations",
        "recommended", "suggestion", "suggestions", "suggested", "newsletter", "news", "digest", "trending",
        "highlights", "inspiration", "rewards", "reward", "loyalty", "cashback", "partner", "partners",
        "announcement", "announcements", "engagement", "retention", "reengagement", "upsell", "survey",
        "surveys", "feedback", "tips", "explore", "discover", "whats new", "what's new", "for you",
        "personalized", "personalised", "exclusive", "giveaway", "contest", "push marketing",
        "braze", "mixpanel", "clevertap", "moengage", "leanplum", "airship", "iterable", "insider",
    )
    private val promoAr = listOf(
        "عرض", "عروض", "خصم", "خصومات", "تخفيض", "تخفيضات", "كوبون", "قسيمة", "قسائم", "ترويج",
        "تسويق", "إعلان", "اعلان", "إعلانات", "اعلانات", "مقترح", "اقتراح", "توصيات", "نشرة", "أخبار",
        "اخبار", "مكافآت", "مكافأة", "حصري",
    )
    private val useful = listOf(
        "order", "orders", "delivery", "deliveries", "shipping", "shipment", "tracking", "track", "courier",
        "ride", "rides", "trip", "trips", "driver", "booking", "bookings", "reservation", "ticket", "tickets",
        "flight", "boarding", "payment", "payments", "transaction", "transactions", "transfer", "card",
        "receipt", "receipts", "invoice", "bill", "security", "secure", "otp", "code", "codes", "verification",
        "login", "sign in", "signin", "password", "account", "fraud", "alert", "alerts", "message", "messages",
        "chat", "chats", "dm", "direct", "conversation", "conversations", "mention", "mentions", "reply",
        "replies", "call", "calls", "missed", "voicemail", "reminder", "reminders", "alarm", "alarms", "timer",
        "calendar", "event", "events", "meeting", "download", "downloads", "upload", "sync", "backup",
        "update status", "status", "service", "foreground", "media", "playback", "now playing", "navigation",
        "location", "emergency", "safety", "sos", "health", "medication", "appointment", "family", "contact",
        "contacts", "email", "mail", "sms", "incoming", "outgoing", "upcoming", "arrival",
        "arriving", "pickup", "dropoff", "refund", "refunds", "balance", "statement", "otp code",
    )
    private val usefulAr = listOf(
        "طلب", "طلبات", "طلبك", "توصيل", "شحن", "شحنة", "تتبع", "رحلة", "رحلات", "سائق", "حجز", "تذكرة",
        "دفع", "مدفوعات", "معاملة", "معاملات", "تحويل", "بطاقة", "إيصال", "فاتورة", "أمان", "امان", "رمز",
        "تحقق", "حساب", "رسالة", "رسائل", "محادثة", "محادثات", "مكالمة", "مكالمات", "تذكير", "منبه",
        "موعد", "تنبيه", "تنبيهات", "استرداد", "رصيد",
    )
    fun sort(c: ChannelInfo): Verdict = sort(c.id, c.name, c.description, c.group)

    fun sort(id: String, name: String, description: String, group: String): Verdict =
        judge(splitId(id) + " " + name) ?: judge(description + " " + group) ?: Verdict.Unsure

    /** Promo or Useful when [text] matches only one side; Unsure when both; null when neither. */
    private fun judge(text: String): Verdict? {
        val phrase = " " + latinWords(text).joinToString(" ") + " "
        fun hit(list: List<String>) = list.any { phrase.contains(" $it ") }
        fun hitAr(list: List<String>) = list.any { text.contains(it) }
        val isUseful = hit(useful) || hitAr(usefulAr)
        val isPromo = hit(promo) || hitAr(promoAr)
        return when {
            isUseful && isPromo -> Verdict.Unsure
            isUseful -> Verdict.Useful
            isPromo -> Verdict.Promo
            else -> null
        }
    }

    // "push_marketing.v2" -> "push marketing v2"; "orderStatus" -> "order Status".
    internal fun splitId(id: String): String =
        id.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("[_\\-.:/]+"), " ")

    internal fun latinWords(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace("’", "'")
            .split(Regex("[^a-z0-9']+"))
            .filter { it.isNotEmpty() }
}
