package nixconf.prune.model

import org.junit.Assert.assertEquals
import org.junit.Test

// Synthetic fixtures only: made-up apps and channels shaped like real ones.
class KeywordSorterTest {
    private fun sort(id: String, name: String, description: String = "", group: String = "") =
        KeywordSorter.sort(id, name, description, group)

    @Test fun promoNames() {
        assertEquals(Verdict.Promo, sort("promotions", "Promotions and offers", "Discounts, vouchers and partner deals"))
        assertEquals(Verdict.Promo, sort("push_marketing", "Marketing"))
        assertEquals(Verdict.Promo, sort("recs", "Recommendations", "Restaurants you might like"))
        assertEquals(Verdict.Promo, sort("deals_of_the_day", "Deals of the day"))
        assertEquals(Verdict.Promo, sort("com.braze.default", "Default"))
    }

    @Test fun usefulNames() {
        assertEquals(Verdict.Useful, sort("ride_updates", "Ride updates", "Driver arriving, trip started, receipts"))
        assertEquals(Verdict.Useful, sort("orderStatus", "Order status"))
        assertEquals(Verdict.Useful, sort("security", "Security", "Sign-in codes and alerts"))
        assertEquals(Verdict.Useful, sort("msg", "Messages"))
    }

    @Test fun arabic() {
        assertEquals(Verdict.Promo, sort("offers_ar", "العروض", "عروض وخصومات يومية"))
        assertEquals(Verdict.Useful, sort("orders_ar", "حالة الطلب"))
    }

    @Test fun nameDecidesBeforeDescription() {
        // The name says promo; a description mentioning orders doesn't rescue it.
        assertEquals(Verdict.Promo, sort("promo", "Promotions", "Offers on your next order"))
        // The name says nothing: the description decides.
        assertEquals(Verdict.Promo, sort("ch_7", "Channel 7", "Weekly deals and coupons"))
    }

    @Test fun conflictsAndGenericAreUnsure() {
        assertEquals(Verdict.Unsure, sort("order_offers", "Order offers"))
        assertEquals(Verdict.Unsure, sort("general", "General"))
        assertEquals(Verdict.Unsure, sort("misc", "Other"))
    }

    @Test fun idSplitting() {
        assertEquals("push marketing v2", KeywordSorter.splitId("push_marketing.v2"))
        assertEquals("order Status", KeywordSorter.splitId("orderStatus"))
    }
}
