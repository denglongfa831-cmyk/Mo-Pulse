import android.content.ContextWrapper;
import android.content.SharedPreferences;
import com.moqiu.monex.pulse.recording.*;
import java.lang.reflect.Proxy;
import java.util.*;

class RecordingCheck extends ContextWrapper {
    private final Map<String, Map<String, Object>> db = new HashMap<>();

    RecordingCheck() { super(null); }

    @Override public SharedPreferences getSharedPreferences(String file, int mode) {
        var values = db.computeIfAbsent(file, key -> new HashMap<>());
        return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{SharedPreferences.class, SharedPreferences.Editor.class}, (proxy, method, args) -> {
                String name = method.getName();
                if (name.equals("edit")) return proxy;
                if (name.equals("apply")) return null;
                if (name.startsWith("put")) {
                    values.put((String) args[0], args[1]);
                    return proxy;
                }
                return values.getOrDefault(args[0], args[1]);
            });
    }

    public static void main(String[] args) throws Exception {
        RecordingCheck c = new RecordingCheck();
        c.getSharedPreferences("screen_video", 0).edit()
            .putInt("resolution", 2).putInt("fps", 90).putLong("limit", 555).apply();
        c.getSharedPreferences("screen_replay", 0).edit()
            .putInt("resolution", 4).putInt("fps", 0).putLong("limit", 15)
            .putBoolean("auto", true).putStringSet("games", Set.of("racer")).apply();
        var movie = ScreenOptions.Companion.read(c, false);
        var replay = ScreenOptions.Companion.read(c, true);
        assert movie.equals(new ScreenOptions(2, 90, 555, Quality.Custom, true, 16));
        assert replay.equals(new ScreenOptions(4, 0, 15, Quality.Custom, true, 16));
        for (Quality q : Quality.values()) {
            var next = new ScreenOptions(1, 120, 555, q, false, 79);
            next.save(c, false);
            assert next.equals(ScreenOptions.Companion.read(c, false));
            assert ScreenOptions.Companion.read(c, true).equals(replay);
        }
        var newReplay = new ScreenOptions(4, 0, 15, Quality.Ultra, false, 2);
        newReplay.save(c, true);
        assert ScreenOptions.Companion.read(c, true).equals(newReplay);
        assert ScreenOptions.Companion.read(c, false).getMbps() == 79;
        assert c.db.get("screen_replay").get("auto").equals(true);
        assert c.db.get("screen_replay").get("games").equals(Set.of("racer"));
        assert ReplaySettings.INSTANCE.read(c).getWatching();
        assert ReplaySettings.INSTANCE.read(c).getGames().equals(Set.of("racer"));
        System.out.println("legacy, distinct stores, retained manual bitrate and game list passed");
        diskReplay();
    }

    private static void diskReplay() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("mopulse-ring-");
        var block = java.nio.ByteBuffer.allocateDirect(480_000);
        var capacity = VideoBudget.INSTANCE.capacity(80_000_000, 120, 1);
        try (var ring = new ReplayRing(dir.toFile(), 120, capacity, 4 << 20, true, true,
                dir.toFile()::getUsableSpace)) {
            for (int i = 0; i <= 14_400; i++) append(ring, block, i);
            try (var first = ring.snapshot()) {
                for (int i = 14_401; i <= 14_520; i++) append(ring, block, i);
                try (var second = ring.snapshot()) {
                    ring.close();
                    verify(first, 0);
                    verify(second, 120);
                }
            }
        } finally {
            java.nio.file.Files.delete(dir);
        }
    }

    private static void append(ReplayRing ring, java.nio.ByteBuffer data, int i) {
        boolean key = i % 120 == 0;
        data.clear().putInt(i).flip().limit(key ? 480_000 : 80_000);
        ring.append(data, i * 1_000_000L / 120, true, key, i);
        if (key) ring.focus(true, i);
    }

    private static void verify(ReplayRing.Clip clip, int start) {
        assert clip.getSizeBytes() == 1_200_480_000L;
        assert clip.getFrames().get(14_400).getPts() - clip.getOrigin() == 120_000_000L;
        var buffer = java.nio.ByteBuffer.allocateDirect(1 << 20);
        int[] next = { start };
        clip.readSamples(buffer, (frame, offset) -> {
            assert buffer.getInt(offset) == next[0]++;
            return kotlin.Unit.INSTANCE;
        });
        assert next[0] == start + 14_401;
        System.out.println("120 s snapshot verified after ring shutdown, bytes " + clip.getSizeBytes());
    }
}
