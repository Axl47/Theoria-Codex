package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowClipboardImportRuleTest {
    private fun findings(imports: String): Int = WindowClipboardImportRule(Config.empty).lint("$imports\n\nval unused = 0\n").size

    @Test
    fun `a raw dialog or bottom sheet import, or a star import that could bring one, is reported (ADR 0187)`() {
        val reported = listOf(
            "import androidx.compose.ui.window.Dialog",
            "import androidx.compose.material3.AlertDialog",
            "import androidx.compose.material3.BasicAlertDialog",
            "import androidx.compose.material3.DatePickerDialog",
            "import androidx.compose.material3.TimePickerDialog",
            "import androidx.compose.material3.ModalBottomSheet",
            "import androidx.compose.material3.*",
            "import androidx.compose.ui.window.*",
        )

        assertEquals(reported.map { 1 }, reported.map { findings(it) })
    }

    @Test
    fun `window settings and ui-kit windows are not reported`() {
        val silent = listOf(
            "import androidx.compose.ui.window.DialogProperties",
            "import androidx.compose.material3.AlertDialogDefaults",
            "import androidx.compose.material3.ModalBottomSheetProperties",
            "import com.theoriacodex.app.ui.components.TheoriaDialog",
        )

        assertEquals(silent.map { 0 }, silent.map { findings(it) })
    }
}
