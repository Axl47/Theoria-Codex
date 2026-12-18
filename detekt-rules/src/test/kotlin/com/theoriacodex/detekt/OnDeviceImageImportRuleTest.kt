package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class OnDeviceImageImportRuleTest {
    private fun findings(imports: String): Int = OnDeviceImageImportRule(Config.empty).lint("$imports\n\nval unused = 0\n").size

    @Test
    fun `a network client, image loader or source adapter import is reported (ADR 0246)`() {
        val reported = listOf(
            "import okhttp3.OkHttpClient",
            "import java.net.HttpURLConnection",
            "import javax.net.ssl.SSLSocketFactory",
            "import android.net.http.HttpEngine",
            "import io.ktor.client.HttpClient",
            "import retrofit2.Retrofit",
            "import coil.imageLoader",
            "import coil3.imageLoader",
            "import com.theoriacodex.app.network.AppHttpClients",
            "import com.theoriacodex.app.di.AppContainer",
            "import com.theoriacodex.sources.pixiv.PixivSourceAdapter",
        )

        assertEquals(reported.map { 1 }, reported.map { findings(it) })
    }

    @Test
    fun `local picture, media and UI imports are not reported`() {
        val silent = listOf(
            "import android.net.Uri",
            "import android.graphics.ImageDecoder",
            "import com.theoriacodex.app.media.localPictureHash",
            "import androidx.compose.material3.ModalBottomSheet",
            "import java.nio.ByteBuffer",
        )

        assertEquals(silent.map { 0 }, silent.map { findings(it) })
    }
}
