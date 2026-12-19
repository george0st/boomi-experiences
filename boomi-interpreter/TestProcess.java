/**
 * Process "TestProcess".
 * Generated from Boomi_TestProcess_v01.xml by BoomiFlowGenerator.
 * This class is standalone and does not need the XML at runtime.
 *
 * Flow: Start -> Property -> Notify -> End
 */
public class TestProcess {

    public static void main(String[] args) {
        // --- Shape: Start (start) ---
        // Remember the start time so the total execution time can be reported at the end.
        long startNanos = System.nanoTime();

        // --- Shape: Property (documentproperties) ---
        String DPP_Test = "TEST";

        // --- Shape: Notify (notify) ---
        String message = "Testing output with usage Dynamic Process Propery: " + DPP_Test + "";
        System.out.println("[INFO] " + message);

        // --- Shape: End (stop) ---
        // Report how long the execution took (seconds, milliseconds and nanoseconds).
        long elapsedNanos = System.nanoTime() - startNanos;
        long seconds = elapsedNanos / 1_000_000_000L;
        long millis = (elapsedNanos / 1_000_000L) % 1000;
        long nanos = elapsedNanos % 1_000_000L;
        // Visual separator between the process output and the execution time.
        System.out.println("----------------------------------------");
        // Locale.GERMANY gives a dot as the thousands separator (e.g. 5.000).
        System.out.println(String.format(java.util.Locale.GERMANY,
                "Execution time: %,d s %,d ms %,d ns (total %,d ns)",
                seconds, millis, nanos, elapsedNanos));
        // Process end.
        return;
    }
}
