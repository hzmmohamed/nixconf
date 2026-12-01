package nixconf.prune

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nixconf.prune.model.Action
import nixconf.prune.model.ChannelInfo
import nixconf.prune.model.ChannelState
import nixconf.prune.model.Importance

/**
 * Debug builds only (Prune α): checks over ADB that never touch the user's other apps.
 *
 *   adb shell am start -n nixconf.prune.alpha/nixconf.prune.ui.PruneActivity --es selftest <pkg>
 *     For each channel of <pkg> (one of this repo's apps, e.g. nixconf.grove.alpha): No buzz,
 *     Block, then restore, reading each back; results to logcat tag PruneSelfTest.
 *   adb shell am start -n nixconf.prune.alpha/nixconf.prune.ui.PruneActivity --ez fixtures true
 *     Shows made-up channels instead of a scan (screenshots); actions on them fail as "gone".
 *     With --ez selectPromos true, the promos are selected (the action bar).
 */
object DebugHooks {
    private const val TAG = "PruneSelfTest"

    fun handle(context: Context, intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        intent.getStringExtra("selftest")?.let { selfTest(context, it) }
        if (intent.getBooleanExtra("fixtures", false)) {
            Prune.showFixtures(fixtures)
            // Input injection needs Xiaomi's "USB debugging (Security settings)": select from here.
            if (intent.getBooleanExtra("selectPromos", false)) {
                val ui = Prune.ui.value
                Prune.select(fixtures.filter { ui.verdict(it.key) == nixconf.prune.model.Verdict.Promo && !it.state.blocked }.map { it.key }, true)
            }
        }
    }

    private fun selfTest(context: Context, pkg: String) {
        if (pkg == context.packageName) return
        CoroutineScope(Dispatchers.IO).launch {
            val listener = withTimeoutOrNull(10_000) { PruneListener.connected.filterNotNull().first() }
            if (listener == null) {
                Log.e(TAG, "FAIL listener not connected")
                return@launch
            }
            val channels = runCatching { listener.getNotificationChannels(pkg, Process.myUserHandle()) }
                .onFailure { Log.e(TAG, "FAIL read: $it") }.getOrNull() ?: return@launch
            Log.i(TAG, "read ${channels.size} channels of $pkg")
            var ok = true
            for (c in channels) {
                val original = c.state()
                for (action in listOf(Action.NoBuzz, Action.Block)) {
                    val r = Applier.change(listener, pkg, c.id) { action.applyTo(it) }
                    val pass = r is Applied.Done && r.after == action.applyTo(r.before)
                    ok = ok && pass
                    Log.i(TAG, "${if (pass) "ok" else "FAIL"} ${c.id} $action: $r")
                }
                // Vibration both ways (NoBuzz is a no-op on a channel that is already quiet).
                val flip = Applier.change(listener, pkg, c.id) { original.copy(vibrates = !original.vibrates) }
                val flipped = flip is Applied.Done && flip.after.vibrates == !original.vibrates
                ok = ok && flipped
                Log.i(TAG, "${if (flipped) "ok" else "FAIL"} ${c.id} vibration ${!original.vibrates}: $flip")
                val back = Applier.change(listener, pkg, c.id) { original }
                val pass = back is Applied.Done && back.after == original
                ok = ok && pass
                Log.i(TAG, "${if (pass) "ok" else "FAIL"} ${c.id} restore: $back")
            }
            Log.i(TAG, if (ok) "PASS" else "FAIL")
        }
    }

    // Made-up apps and channels, shaped like real ones (design/prune/prune.html).
    private val fixtures: List<ChannelInfo> = buildList {
        fun add(pkg: String, app: String, id: String, name: String, desc: String = "", group: String = "", importance: Int = Importance.DEFAULT, vibrates: Boolean = true) =
            add(ChannelInfo(pkg, app, id, name, desc, group, ChannelState(importance, vibrates)))
        add("com.example.rides", "Swift Rides", "promotions", "Promotions and offers", "Discounts, vouchers and partner deals")
        add("com.example.rides", "Swift Rides", "ride_updates", "Ride updates", "Driver arriving, trip started, receipts", importance = Importance.HIGH)
        add("com.example.rides", "Swift Rides", "rewards", "Rewards", "Points you earned")
        add("com.example.food", "Talabite", "offers_ar", "العروض", "عروض وخصومات يومية")
        add("com.example.food", "Talabite", "order_status", "Order status", "Your order is on its way", importance = Importance.HIGH)
        add("com.example.food", "Talabite", "recs", "Recommendations", "Restaurants you might like", importance = Importance.LOW)
        add("com.example.shop", "MarketHub", "deals", "Deals of the day")
        add("com.example.shop", "MarketHub", "price_drop", "Price drops", "Items in your wishlist got cheaper")
        add("com.example.shop", "MarketHub", "shipping", "Shipping", "Delivery and returns", importance = Importance.HIGH)
        add("com.example.bank", "NileBank", "transactions", "Transactions", "Card payments and transfers", importance = Importance.HIGH)
        add("com.example.bank", "NileBank", "marketing", "Marketing", "Product news", importance = Importance.NONE)
        add("com.example.bank", "NileBank", "security", "Security", "Sign-in codes and alerts", importance = Importance.HIGH)
        add("com.example.stream", "StreamBox", "episodes", "New episodes")
        add("com.example.stream", "StreamBox", "general", "General", vibrates = false)
    }
}
