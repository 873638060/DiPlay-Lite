package com.shilapi.xcertplay

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import com.shilapi.xcertplay.settings.SettingsAppearance
import com.shilapi.xcertplay.settings.SettingsTheme
import com.shilapi.xcertplay.host.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class HomeCompactLayoutTest {
    @Config(sdk = [23, 29], qualifiers = "en-w900dp-h400dp-land")
    @Test fun shortWideHomeUsesTwoPanels() {
        assertEquals(LinearLayout.HORIZONTAL, panels(multiWindow = true).orientation)
    }

    @Config(qualifiers = "en-w500dp-h800dp")
    @Test fun narrowHomeStacksTheSameActions() {
        assertEquals(LinearLayout.VERTICAL, panels(multiWindow = false).orientation)
    }

    @Test fun homeUsesTheSelectedSettingsAppearance() {
        val activity = Robolectric.buildActivity(DiPlayActivity::class.java).setup().get()
        NavigationMusicProfile.enabled = true
        try {
            for ((appearance, theme) in listOf(
                SettingsAppearance.LIGHT to SettingsTheme.FLUENT_LIGHT,
                SettingsAppearance.DARK to SettingsTheme.FLUENT_DARK,
            )) {
                SettingsAppearance.save(activity, appearance)
                ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
                assertEquals(theme, ReflectionHelpers.getField<SettingsTheme>(activity, "settingsPalette"))
            }
        } finally {
            SettingsAppearance.save(activity, SettingsAppearance.SYSTEM)
            NavigationMusicProfile.enabled = false
        }
    }

    private fun panels(multiWindow: Boolean): LinearLayout {
        val activity = Robolectric.buildActivity(DiPlayActivity::class.java).setup().get()
        shadowOf(activity).setInMultiWindowMode(multiWindow)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "render")
        val buttons = descendants(activity.window.decorView).filterIsInstance<Button>().toList()
        val connect = buttons.single { it.text == activity.getString(R.string.connect_phone) }
        val usb = buttons.single { it.text == activity.getString(R.string.connect_with_usb) }
        val settings = buttons.single { it.text == activity.getString(R.string.settings) }
        assertSame(usb.parent, settings.parent)
        assertSame(connect.parent.parent, usb.parent.parent)
        return usb.parent.parent as LinearLayout
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }
}
