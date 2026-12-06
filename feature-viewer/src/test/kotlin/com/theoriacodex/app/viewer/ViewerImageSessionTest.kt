package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.drawable.Animatable
import android.graphics.drawable.ColorDrawable
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerImageSessionTest {
    @Test fun `a decoded animation counts as motion, including a fallback the animated player reports as still (ADR 0254)`() {
        val image = ImageRef("https://example.test/1.jpg", null, "image/jpeg")
        val still = ImageRef("https://example.test/2.webp", null, "image/webp")
        val session = ViewerImageSession()
        session.recordDecoded(image, ColorDrawable())
        assertEquals(false, session.moves(ViewerMediaKind.IMAGE, image))
        session.recordDecoded(image, AnimatedDrawable())
        assertEquals(true, session.moves(ViewerMediaKind.IMAGE, image))
        session.recordStill(still, ColorDrawable())
        assertEquals(false, session.moves(ViewerMediaKind.ANIMATED_WEBP, still))
        val fallback = ImageRef("https://example.test/3.webp", null, "image/webp")
        session.recordStill(fallback, AnimatedDrawable())
        assertEquals(false, session.isAnimated(ViewerMediaKind.ANIMATED_WEBP, fallback))
        assertEquals(true, session.moves(ViewerMediaKind.ANIMATED_WEBP, fallback))
    }

    private class AnimatedDrawable : ColorDrawable(), Animatable {
        override fun start() = Unit
        override fun stop() = Unit
        override fun isRunning() = true
    }
}
