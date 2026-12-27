// Run on the same host JVM and native library. Times include observer accounting.
// This compares JNI observation cost only. It does not measure end-to-end audio latency.
import com.shilapi.xcertplay.media.MediaDiagnostics;
import com.shilapi.xcertplay.media.MediaShadow;
import java.util.Arrays;
import java.util.Locale;

class NavigationBench {
    static final int N = 250_000;
    static long time(MediaShadow observer, boolean fused, int base) {
        long calls = observer.getChecked();
        long start = System.nanoTime();
        for (int j = 0; j < N; j++) {
            int seq = (base+j) & 65535;
            long next = (seq+1) & 65535;
            if (fused) {
                observer.check(9, next << 2, 0, seq, seq, 0, 0);
            } else {
                observer.check(1, 0, 0, seq, seq, 0, 0);
                observer.check(4, next, 0, seq, seq, 0, 0);
            }
        }
        long elapsed = System.nanoTime() - start;
        if (observer.getDifferences() != 0L || observer.getChecked() - calls != (fused ? N : 2L*N)) {
            throw new AssertionError(observer.summary());
        }
        return elapsed;
    }
    public static void main(String[] args) {
        MediaDiagnostics.INSTANCE.start();
        MediaShadow observer = MediaShadow.Companion.getNavigation();
        long[] two = new long[31], one = new long[31];
        for (int i=-6; i<two.length; i++) {
            boolean firstFused = (i&1) == 0;
            long a = time(observer, firstFused, i*N);
            long b = time(observer, !firstFused, i*N);
            if (i<0) continue;
            two[i] = firstFused ? b : a;
            one[i] = firstFused ? a : b;
            System.out.println("round="+i+" splitNs="+two[i]+" combinedNs="+one[i]);
        }
        Arrays.sort(two);
        Arrays.sort(one);
        System.out.printf(Locale.ROOT,
            "perRound=%d rounds=%d warmup=6 medianNsPerPacketSplit=%.2f medianNsPerPacketCombined=%.2f calls=2->1 %s%n",
             N,one.length,two[15]/(double)N,one[15]/(double)N,observer.summary());
    }
}
