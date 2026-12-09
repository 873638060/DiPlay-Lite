package com.shilapi.xcertplay

import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.hud.BydFieldProbeResult
import com.shilapi.xcertplay.hud.BydFieldSource
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.hud.BydReadAddress
import com.shilapi.xcertplay.hud.BydVehicleCapabilities
import com.shilapi.xcertplay.hud.BydVehicleField
import com.shilapi.xcertplay.hud.BydVehicleFieldStore
import com.shilapi.xcertplay.hud.BydVehicleProbeOutcome
import com.shilapi.xcertplay.transport.VehicleGear
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.transport.VehicleStatusProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
@LooperMode(LooperMode.Mode.PAUSED)
class BydVehicleDataSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var controller: ActivityController<DiPlayActivity>? = null
    private val activity get() = requireNotNull(controller).get()

    @Before fun setUp() {
        shadowOf(context.packageManager).removePackage("com.byd.amapservice")
        context.getSharedPreferences("diplay_byd_outputs", 0).edit().clear().commit()
        context.getSharedPreferences("diplay_byd_vehicle_fields", 0).edit().clear().commit()
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
        controller?.pause()?.stop()?.destroy()
        shadowOf(context.packageManager).removePackage("com.byd.amapservice")
    }

    @Test fun clusterSongSwitchStaysInTheBydNavigationSectionOnly() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "com.byd.amapservice" })
        openSettings()
        openCategory(R.string.settings_navigation)

        assertTrue(texts().any { it.text == activity.getString(R.string.byd_navigation) })
        assertEquals(1, switches().count { it.contentDescription == activity.getString(R.string.cluster_song) })
        openCategory(R.string.settings_advanced)
        assertEquals(0, switches().count { it.contentDescription == activity.getString(R.string.cluster_song) })
    }

    @Test fun samePageRenderKeepsScrollAndPageChangeStartsAtTop() {
        openSettings()
        openCategory(R.string.settings_display)
        val first = layoutRoot()
        first.scrollTo(0, 400)
        val savedY = first.scrollY
        assertTrue(savedY > 0)

        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
        val second = layoutRoot()
        assertEquals(savedY, second.scrollY)

        ReflectionHelpers.setField(activity, "settingsCategory", SettingsCategory.ABOUT)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
        val third = layoutRoot()
        assertEquals(0, third.scrollY)
    }

    @Test fun rendersBeforeTheNextLayoutKeepTheScroll() {
        openSettings()
        openCategory(R.string.settings_display)
        val first = layoutRoot()
        first.scrollTo(0, 400)
        val savedY = first.scrollY
        assertTrue(savedY > 0)

        // A result arriving behind CarPlay: a stopped window dispatches pre-draw but skips layout.
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
        activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
        // Back from CarPlay: onNewIntent and onResume both render before the next frame.
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")

        assertEquals(savedY, layoutRoot().scrollY)
    }

    private fun openSettings() {
        controller = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(context, DiPlayActivity::class.java).putExtra("page", "settings"),
        ).setup()
    }

    private fun openCategory(title: Int) = selectSettingsCategoryForTest(activity, title)

    private fun switches(): Sequence<Switch> = descendants(activity.window.decorView).filterIsInstance<Switch>()

    private fun texts(): Sequence<TextView> = descendants(activity.window.decorView).filterIsInstance<TextView>()

    private fun layoutRoot(): ScrollView {
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 600)
        return descendants(decor).filterIsInstance<ScrollView>().first()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
