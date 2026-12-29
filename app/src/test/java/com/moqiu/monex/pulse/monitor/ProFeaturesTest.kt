package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.recording.*
import org.junit.Assert.*
import org.junit.Test

class ProFeaturesTest {
    @Test fun shellCannotRequestThermalOrBusyAndPackageIsPositional() {
        assertNull(MonitorRead.Hardware.arguments("2000:cfgl:com.example"))
        assertNull(MonitorRead.Hardware.arguments("2000:t:-"))
        assertNull(MonitorRead.Hardware.arguments("0:f:com.example;id"))
        assertEquals("com.game",MonitorRead.Hardware.arguments("0:cfglto:com.game")!!.last())
        assertEquals("-",MonitorRead.Hardware.arguments("2000:cfgo:-")!!.last())
    }

    @Test fun verifyOwnerAndUnitsAndComputeDeltaWithoutDoubleCountingGuest() {
        for (owner in ExecutionIdentity.entries) {
            val parser = HardwareParser()
            fun row(cpu: String) = "uid="+owner.uid+"\ncpu "+cpu+"\ncpu0 "+cpu+
                "\nonline=0-2,4\ncpu0=2860000\ncpu3=1000000\ngpu=456000000\ntc=52000\ntg=9999999\nbusy=35%\npss=2048"
            val a = parser.read(row("1 0 1 3 0 0 0 0 0"),owner,1000000000L)!!
            assertNull(a.cpu)
            assertEquals(2860.0,a.fastest!!,0.0)
            assertFalse(3 in a.clocks)
            assertEquals(setOf(0,1,2,4),a.online)
            assertEquals(456.0,a.gpuMHz!!,0.0)
            assertEquals(if (owner.root) 35.0 else null,a.gpu)
            assertEquals(if (owner.root) 52.0 else null,a.cpuC)
            assertNull(a.gpuC)
            assertEquals(2.0,a.pss!!,0.0)
            val b = parser.read(row("3 0 2 4 0 0 0 0 2"),owner,2000000000L)!!
            assertEquals(75.0,b.cpu!!,0.0)
            assertEquals(b.cpu,b.loads[0])
            assertNull(parser.read("uid=999",owner,3000000000L))
            assertNull(parser.read(row("1 0 1 1 0 0 0 0"),owner,3000000000L)!!.cpu)
            assertNull(parser.read("uid="+owner.uid,owner,3000000000L))
        }
    }

    @Test fun noLayoutFlappingDuringGaps() {
        val c = Availability(ExecutionIdentity.ShizukuShell)
        assertEquals(Support.No,c.states[Source.Gpu])
        c.update(Hardware(1,cpu=45.0),"c")
        repeat(8) { c.update(Hardware(2),"cfg") }
        assertEquals(Support.Missing,c.states[Source.Cpu])
        assertEquals(Support.No,c.states[Source.Clock])
        c.update(Hardware(3,cpu=67.0),"c")
        assertEquals(Support.Yes,c.states[Source.Cpu])
        assertEquals(Support.Checking,Availability(ExecutionIdentity.ShizukuRoot).states[Source.Gpu])
    }

    @Test fun frameEnergyUsesEntireIntervalAndRejectsGapsAndDuplicates() {
        val start = 1_000_000_000L
        val meter = AlignedFrames(listOf(PowerSegment(start,start+505000000,4.0,4.0),
            PowerSegment(start+505000000,start*2,4.0,4.0),
            PowerSegment(start*3,start*4,4.0,4.0)))
        repeat(200) { i ->
            val from = start+i*10_000_000L
            repeat(2) { meter.accept(from,from+10_000_000) }
        }
        val e = meter.result()!!
        assertEquals(100L,e.frames)
        assertEquals(25.0,e.fpsW,1e-6)
        assertEquals(40.0,e.mj,1e-6)
        assertEquals(4.0,e.watts,1e-6)
    }

    @Test fun gradesAndMissingData() {
        assertEquals(listOf("S+","S","A","B","C","D"),listOf(95,94,89,79,69,59).map(::grade))
        assertNull(smoothScore(null,60.0,1.0,60.0,0.0,60.0,0.0,35.0))
        assertNull(smoothScore(60,29.0,1.0,60.0,0.0,60.0,0.0,35.0))
        assertNull(smoothScore(60,60.0,.69,60.0,0.0,60.0,0.0,35.0))
        assertNull(smoothScore(60,60.0,1.0,60.0,0.0,null,0.0,35.0))
        assertEquals(100,smoothScore(60,60.0,1.0,60.0,0.0,60.0,0.0,35.0)!!.points)
        assertEquals(75,smoothScore(120,60.0,1.0,60.0,0.0,60.0,0.0,35.0)!!.points)
    }

    @Test fun onlyStableUninterruptedDischargePredicts() {
        val app = ForegroundApp("com.game","Main",null)
        val data = (1..75).map { MonitorSample("id",it*1000000000L,app,null,null,null,null,emptyList(),emptyList(),
            false,"",4.0,PowerDirection.Discharging,30.0,null,"",frameAttempt=false) }
        fun run(samples: List<MonitorSample>, remaining: Long? = 12_000_000_000) =
            forecast(samples,remaining,data.last().elapsedNs)
        assertEquals(3.0,run(data)!!,1e-6)
        assertNull(run(data.takeLast(60)))
        assertNull(run(data,null))
        assertNull(run(data,Long.MIN_VALUE))
        assertNull(run(data + data.last().copy(direction=PowerDirection.Charging)))
        assertNull(run(data.mapIndexed { i,s -> s.copy(watts=if (i%2==0) 10.0 else 1.0) }))
        assertNull(run(data.filterIndexed { i,_ -> i !in 45..53 }))
    }

    @Test fun transitionsIgnorePanelsQuickReturnsAndOldFocus() {
        val gate = StableGame()
        assertFalse(gate.accept("A",false,0))
        assertTrue(gate.accept("A",false,1500))
        assertFalse(gate.accept(null,true,8000))
        assertFalse(gate.accept(null,false,8500))
        assertFalse(gate.accept("A",false,9500))
        assertFalse(gate.accept("B",false,10400))
        assertFalse(gate.accept("A",false,10100))
        assertTrue(gate.accept("B",false,12000))
        assertFalse(gate.accept(null,false,13000))
        assertTrue(gate.accept(null,false,18100))
        assertNull(gate.active)
    }

    @Test fun profileRoundTripPreservesThreeStateChoices() {
        val p = GameProfile(119.9f,null,420,Quality.Ultra,Quality.Eco,false,true,null,90)
        assertEquals(p,GameProfile.decode(p.encode()))
        assertEquals(GameProfile(),GameProfile.decode(GameProfile().encode()))
        assertNull(GameProfile.decode("broken"))
    }
}
