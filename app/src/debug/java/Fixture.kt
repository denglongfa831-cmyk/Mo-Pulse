package com.moqiu.monex.pulse

import android.os.Bundle
import android.provider.MediaStore.Video.Media
import android.content.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.recording.*
import com.moqiu.monex.pulse.ui.*
import kotlinx.coroutines.*

class Fixture: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode")
        if (mode == "root" || mode == "adb") {
            val root = mode == "root"
            val uid = if (root) ExecutionIdentity.Su else ExecutionIdentity.Wireless
            DeviceAbilities.sources.value = uid to Source.entries.associateWith {
                if (root || !it.name.startsWith("Gpu") && it != Source.CpuTemp) Support.Yes else Support.No
            }
            val h = Hardware(2000000000, 28.6, (0..7).associateWith{ it * 12.3 },
                (0..7).associateWith{ 720.0 + it * 386 }, (0..6).toSet(), 48.8,
                62.1, 810.0, 1100.0, 47.5, "Test GPU", 15900.0, 6200.0, 1588.0, 58.0)
            MonitorRuntime.set(MonitorState(id="fixture",hardware=h, peakPss=1888.0))
            setContent {
                PulseTheme(dark = !root, optical = true) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Caption("测试数据")
                        HardwarePanel()
                    }
                }
            }
        } else lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                val resolver = contentResolver
                val file = if (mode == "hevc") "high" else "normal"
                val values = ContentValues().apply {
                    put(Media.DISPLAY_NAME,"MoPulse_Replay_${System.currentTimeMillis()}_demo.$file.mp4")
                    put(Media.RELATIVE_PATH,"Movies/MoPulse")
                    put(Media.MIME_TYPE,"video/mp4")
                    put(Media.IS_PENDING,1)
                }
                val source = resolver.insert(Media.EXTERNAL_CONTENT_URI, values)!!
                resolver.openOutputStream(source)!!.use { out -> assets.open("$file.mp4").use { it.copyTo(out) } }
                values.clear()
                values.put(Media.IS_PENDING,0)
                resolver.update(source,values,null,null)
                check(previousSync(source, 1230) in 990..1010)
                val before = replays(false).size
                try {
                    trimReplay(source, ClipRange(4000,0,3300)) { if (it > 8) throw CancellationException("test") }
                    error("Should cancel")
                } catch (_: CancellationException) {
                    check(replays(false).size == before)
                    check(getSharedPreferences("replay_pending",0).all.isEmpty())
                    android.util.Log.i("MoCheck", "$file cancellation cleared")
                }
                for (start in listOf(1000, 1230)) {
                    try {
                        val result = trimReplay(source, ClipRange(4000,start,3460)) {}
                        resolver.openInputStream(result)!!.use { src ->
                            java.io.File(filesDir,"$file-$start.mp4").outputStream().use { src.copyTo(it) }
                        }
                        android.util.Log.i("MoCheck","$file $start saved $result items=${replays(false).size}")
                    } catch (e: Exception) { android.util.Log.e("MoCheck","$file $start failed",e) }
                }
                source
            }
            startActivity(Intent(this@Fixture,ReplayPlayer::class.java).setData(uri))
        }
    }
}
