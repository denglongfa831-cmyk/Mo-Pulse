package com.moqiu.monex.pulse.recording

import android.media.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File
import java.nio.*
import java.util.concurrent.atomic.AtomicBoolean

class Fixture: ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val output = ReplayOutput(this,15)
        val session = RecordingSession(this,null,null,output)
        lifecycleScope.launch(Dispatchers.IO) {
            val cls = session.javaClass
            fun field(name:String) = cls.getDeclaredField(name).apply { isAccessible=true }
            fun method(name:String) = cls.declaredMethods.single { it.name==name }.apply { isAccessible=true }
            val sample = cls.declaredClasses.single { it.simpleName=="EncodedSample" }.declaredConstructors.first().apply { isAccessible=true }
            val handle = method("handleEncodedSample")
            val queue = method("queuePcmToEncoder")
            val write = method("writeSample")
            val pending = field("muxerWriteQueue").get(session) as java.util.ArrayDeque<*>
            fun pump() { while(pending.isNotEmpty()) write.invoke(session,pending.removeFirst(),0) }
            val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
            val format = MediaFormat.createAudioFormat("audio/mp4a-latm",48000,2)
            format.setInteger(MediaFormat.KEY_BIT_RATE,128000)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,2)
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            field("audioEncoder").set(session,codec)
            (field("isRecording").get(session) as AtomicBoolean).set(true)
            val startup = field("audioStartup").get(session) as AudioStartup
            startup.reset(true,android.os.SystemClock.elapsedRealtime())
            startup.pauseReplay()
            delay(3100)
            session.route(false,true)
            val base = System.nanoTime()/1000+100000
            val input = MediaExtractor()
            assets.openFd("normal.mp4").use { input.setDataSource(it.fileDescriptor,it.startOffset,it.length) }
            input.selectTrack(0)
            field("videoFormat").set(session,input.getTrackFormat(0))
            field("videoTrackIndex").set(session,0)
            val buf = ByteBuffer.allocateDirect(1024*1024)
            val pcm = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder())
            var n=0
            do {
                buf.clear()
                val size=input.readSampleData(buf,0)
                val pts=input.sampleTime
                val info=MediaCodec.BufferInfo().apply { set(0,size,base+pts,input.sampleFlags and 1) }
                handle.invoke(session,0,sample.newInstance(session,buf,info,true))
                if (pts==0L) {
                    check(!field("muxerStarted").getBoolean(session))
                    delay(2200)
                } else {
                    check(field("muxerStarted").getBoolean(session))
                    check(!field("audioTrackAbandoned").getBoolean(session))
                    while(n*1000000L/48000 < pts) {
                        val time=base+n*1000000L/48000
                        pcm.clear()
                        repeat(1024) {
                            val v=(12000*Math.sin(2*Math.PI*800*n++/48000)).toInt().toShort()
                            pcm.putShort(v).putShort(v)
                        }
                        pcm.flip()
                        check(queue.invoke(session,codec,pcm,4096,time,48000,0)==4096)
                    }
                }
                pump()
            } while(input.advance())
            input.release()
            codec.stop()
            codec.release()
            output.focus(true)
            repeat(3) { output.save() }
            withTimeout(30000) { while(replays(false).size<3) delay(250) }
            val files=replays(false)
            fun copy(uri:android.net.Uri,name:String) {
                contentResolver.openInputStream(uri)!!.use { src -> File(filesDir,"$name.mp4").outputStream().use { src.copyTo(it) } }
            }
            files.forEachIndexed { i,f -> copy(f.uri,"save$i") }
            for (start in listOf(1000,1230)) copy(trimReplay(files.first().uri,ClipRange(4000,start,3460)) {},"trim$start")
            android.util.Log.i("MoCheck","audio exports ready")
        }
    }
}
