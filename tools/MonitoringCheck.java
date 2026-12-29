// Run with the testDebugUnitTest classpath and java -ea -Xmx128m tools/MonitoringCheck.java
// Accelerated synthetic readings only. No hardware, wall-clock or battery benchmark.
import com.moqiu.monex.pulse.monitor.*;
import com.moqiu.monex.pulse.permissions.ExecutionIdentity;
import java.util.ArrayList;

public class MonitoringCheck {
    static final long SECOND = 1_000_000_000L;
    static final int SECONDS = 3600;
    static final int FPS = 120;
    static final int WATTS = 4;

    public static void main(String[] args) {
        if (!MonitoringCheck.class.desiredAssertionStatus()) throw new IllegalStateException("enable assertions");
        for (var identity : ExecutionIdentity.values()) {
            var parser = new HardwareParser();
            var caps = new Availability(identity);
            var segments = new ArrayList<PowerSegment>();
            for (int i = 1; i <= SECONDS; ++i) {
                long time = i * SECOND;
                // One three-second power gap in the middle of a session.
                if (i < 1800 || i >= 1803)
                    segments.add(new PowerSegment(time, time + SECOND, WATTS, WATTS));
                String ticks = " " + i*3 + " 0 0 " + i + " 0 0 0 0\n";
                var batch = new StringBuilder("uid=" + identity.getUid() + "\ncpu" + ticks +
                    "online=0-7\ngpu=550000000\nbusy=35%\ntc=61000\ntg=49000\n");
                for (int core = 0; core < 8; core++) {
                    batch.append("cpu").append(core).append(ticks);
                    if (i % 300 != 0) batch.append("cpu").append(core).append("=2345000\n");
                }
                assert parser.read("uid=9999", identity, time) == null;
                var h = parser.read(batch.toString(), identity, time);
                assert h != null;
                assert parser.read(batch.toString(), identity, time) == null;
                if (i > 1) {
                    assert h.getCpu() == 75.0 && h.getLoads().size() == 8;
                    for (double load : h.getLoads().values()) assert load == 75.0;
                }
                assert (h.getGpu() != null) == identity.getRoot();
                assert (h.getCpuC() != null) == identity.getRoot();
                assert (h.getGpuC() != null) == identity.getRoot();
                caps.update(h, identity.getRoot() ? "cfglto" : "cfgo");
                assert caps.getStates().get(Source.Clock) == (i % 300 == 0 ? Support.Missing : Support.Yes);
                assert caps.getStates().get(Source.Gpu) == (identity.getRoot() ? Support.Yes : Support.No);
            }

            var paired = new AlignedFrames(segments);
            for (long n = 0; n < (long) SECONDS * FPS; n++) {
                long start = SECOND + n * SECOND / FPS;
                long end = SECOND + (n + 1) * SECOND / FPS;
                paired.accept(start, end);
                paired.accept(start, end);
            }
            var result = paired.result();
            assert result.getFrames() == (SECONDS - 3L) * FPS;
            assert result.getSeconds() == SECONDS - 3;
            assert Math.abs(result.getFpsW() - 30) < 1e-6;
            assert Math.abs(result.getMj() - 1000.0 / 30) < 1e-6;
            System.out.println(identity + " passed, paired frames " + result.getFrames());
        }
    }
}
