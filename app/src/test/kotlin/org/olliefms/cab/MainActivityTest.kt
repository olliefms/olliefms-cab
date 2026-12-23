package org.olliefms.cab

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h800dp-notnight")
class MainActivityTest {
    // One test: Compose stops drawing in a second activity of the same run, as its clock outlives Robolectric's.
    @Test
    fun `keeps the screen on, and follows the tablet's light and dark setting at once`() {
        Robolectric.buildActivity(MainActivity::class.java).use { screen ->
            screen.setup()
            val activity = screen.get()
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
            fun look(): Pair<Int, Boolean> {
                // Past the next frame, in which the new colours are drawn.
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
                val view = activity.window.decorView
                val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(picture))
                return picture.getPixel(3, view.height / 2) to WindowCompat.getInsetsController(activity.window, view).isAppearanceLightStatusBars
            }
            fun set(night: Int) = screen.configurationChange(
                Configuration(activity.resources.configuration).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night },
            )
            val night = Color.parseColor("#101715") to false
            assertEquals(Color.WHITE to true, look())
            set(Configuration.UI_MODE_NIGHT_YES)
            assertEquals("the same screen, not a new one", activity, screen.get())
            assertEquals(night, look())
            set(Configuration.UI_MODE_NIGHT_NO)
            assertEquals(Color.WHITE to true, look())
        }
    }
}
