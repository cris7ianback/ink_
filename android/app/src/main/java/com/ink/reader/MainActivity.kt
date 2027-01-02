package com.ink.reader

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ink.reader.ui.InkApp
import kotlinx.coroutines.flow.MutableSharedFlow

object VolumeKeyBus {
    @Volatile
    var readerActive: Boolean = false
    // +1 = next page (Volume Down), -1 = prev page (Volume Up)
    val events = MutableSharedFlow<Int>(extraBufferCapacity = 8)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            InkApp()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (VolumeKeyBus.readerActive) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    VolumeKeyBus.events.tryEmit(1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    VolumeKeyBus.events.tryEmit(-1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
