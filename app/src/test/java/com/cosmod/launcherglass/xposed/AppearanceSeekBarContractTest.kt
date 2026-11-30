package com.cosmod.launcherglass.xposed

import android.content.Context
import android.util.AttributeSet
import com.coui.appcompat.seekbar.COUISeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppearanceSeekBarContractTest {
    @Test
    fun usesAdapterListenerWhenCoreSetterIsAlsoPublic() {
        val seekBar = COUISeekBar::class.java
        assertEquals(2, seekBar.methods.count { it.name == "setOnSeekBarChangeListener" })

        val contract = AppearanceSeekContract(seekBar)

        assertEquals(seekBar, contract.listener?.declaringClass)
        assertEquals(COUISeekBar.Listener::class.java, contract.listener?.parameterTypes?.single())
        assertEquals("onProgress", contract.callback?.name)
    }

    @Test
    fun acceptsFourArgumentConstructorWithStrippedListener() {
        val contract = AppearanceSeekContract(OptimizedSeekBar::class.java)
        assertEquals(OptimizedSeekBar::class.java, contract.listener?.declaringClass)
        assertNull(contract.callback)
    }

    @Suppress("UNUSED_PARAMETER")
    class OptimizedSeekBar(context: Context, attrs: AttributeSet?, attr: Int, style: Int) {
        interface Listener
        fun setOnSeekBarChangeListener(listener: Listener?) = Unit
    }
}
