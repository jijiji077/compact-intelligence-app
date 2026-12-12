package in.compactintelligence.app;

import java.io.File;
import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

final class ModelIntegrity {
    private ModelIntegrity() {}

    static void verify(File file, String expectedSha256, long expectedBytes) throws IOException {
        if (!file.isFile() || (expectedBytes > 0 && file.length() != expectedBytes)) {
            throw new IOException("Model size verification failed. Please download it again.");
        }
        if (expectedSha256 == null || expectedSha256.isEmpty()) return;
        if (!expectedSha256.matches("[a-fA-F0-9]{64}")) throw new IOException("Invalid model checksum.");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[1024 * 1024];
                for (int n; (n = input.read(buffer)) != -1;) digest.update(buffer, 0, n);
            }
            StringBuilder actual = new StringBuilder(64);
            for (byte b : digest.digest()) actual.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            if (!actual.toString().equalsIgnoreCase(expectedSha256)) {
                throw new IOException("Model checksum verification failed. Please download it again.");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable.", e);
        }
    }
}
