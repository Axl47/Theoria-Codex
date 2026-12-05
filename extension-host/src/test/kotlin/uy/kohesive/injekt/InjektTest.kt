package uy.kohesive.injekt

import com.theoriacodex.extensionhost.assertFailsWith
import org.junit.Test
import uy.kohesive.injekt.api.InjektionException

class InjektTest {
    private class Unbound

    @Test
    fun `an unbound type throws InjektionException`() {
        assertFailsWith<InjektionException> { Injekt.getInstance<Unbound>(Unbound::class.java) }
    }
}
