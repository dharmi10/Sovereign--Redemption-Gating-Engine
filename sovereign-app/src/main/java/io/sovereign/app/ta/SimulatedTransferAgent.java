package io.sovereign.app.ta;

import io.sovereign.domain.money.Units;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An in-process transfer agent. Position files are uploaded through the API, which is how a real
 * agent delivers them, and are deliberately allowed to disagree with Sovereign's own register so
 * the break classification of §7 has something to classify.
 */
@Component
public class SimulatedTransferAgent implements TransferAgent {

    private final Map<String, Map<String, Units>> positionFiles = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> notified = new ConcurrentHashMap<>();

    @Override
    public Map<String, Units> positions(String fundId, LocalDate asOf) {
        return Map.copyOf(positionFiles.getOrDefault(key(fundId, asOf), Map.of()));
    }

    @Override
    public boolean hasPositionFile(String fundId, LocalDate asOf) {
        return positionFiles.containsKey(key(fundId, asOf));
    }

    @Override
    public void notifyRegisterMovement(String fundId, LocalDate dealingDate, String investorId,
                                       long microUnitsDelta) {
        notified.computeIfAbsent(key(fundId, dealingDate), key -> new ConcurrentHashMap<>())
                .merge(investorId, microUnitsDelta, Long::sum);
    }

    /** Receives a position file, as the {@code POST /ta/position-files} endpoint does. */
    public void uploadPositionFile(String fundId, LocalDate asOf, Map<String, Units> positions) {
        positionFiles.put(key(fundId, asOf), new TreeMap<>(positions));
    }

    /** What Sovereign told the agent, so a test can assert the notification actually happened. */
    public Map<String, Long> notifiedMovements(String fundId, LocalDate dealingDate) {
        return Map.copyOf(notified.getOrDefault(key(fundId, dealingDate), Map.of()));
    }

    public void reset() {
        positionFiles.clear();
        notified.clear();
    }

    private static String key(String fundId, LocalDate asOf) {
        return fundId + "|" + asOf;
    }
}
