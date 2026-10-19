package io.sovereign.domain.digest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 over canonical JSON, and the deterministic id scheme of §6.
 *
 * <p>The digest exists to prove replay equality, not to defend against tampering. Tamper
 * resistance in Sovereign is where it is in a real fund: database grants, the append-only trigger
 * and an external auditor. A hash-chained log would look impressive and protect against nobody in
 * particular.
 */
public final class Digest {

    private Digest() {
    }

    public static String sha256(String canonical) {
        return HexFormat.of().formatHex(digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    /** {@code sha256(parts joined by "|")}, the scheme every engine-generated id uses. */
    public static String id(String... parts) {
        return sha256(String.join("|", parts));
    }

    /** {@code paymentInstructionId = sha256(periodId | requestId | "PAY")}. */
    public static String paymentInstructionId(String periodId, String requestId) {
        return id(periodId, requestId, "PAY");
    }

    /** {@code fundingTradeId = sha256(periodId | assetClass | "SELL")}. */
    public static String fundingTradeId(String periodId, String assetClass) {
        return id(periodId, assetClass, "SELL");
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
