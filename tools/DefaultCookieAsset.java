import java.nio.file.*;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Build helper, not secret storage: matching material is in the APK. */
public class DefaultCookieAsset {
    private static final int[] LEFT = {49, 141, 81, 79, 249, 47, 128, 181, 146, 50, 57, 126, 70, 46, 19, 176, 251, 33, 124, 45, 213, 21, 91, 147, 99, 151, 48, 124, 61, 196, 101, 79};
    private static final int[] RIGHT = {62, 75, 250, 218, 45, 38, 89, 132, 39, 66, 28, 234, 123, 20, 47, 45, 65, 178, 210, 58, 20, 108, 211, 95, 57, 102, 137, 208, 99, 5, 81, 252};
    private static final byte[] MAGIC = {65, 68, 67, 49};
    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !(args[0].equals("encrypt") || args[0].equals("decrypt"))) {
            System.err.println("Usage: java tools/DefaultCookieAsset.java encrypt|decrypt INPUT OUTPUT");
            System.exit(2);
        }
        Path in = Path.of(args[1]), out = Path.of(args[2]);
        if (in.toAbsolutePath().normalize().equals(out.toAbsolutePath().normalize())) throw new IllegalArgumentException("Input and output must differ");
        byte[] data = Files.readAllBytes(in);
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte)(LEFT[i] ^ RIGHT[i]);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] result;
        try {
            if (args[0].equals("encrypt")) {
                if (data.length == 0 || data.length > 2 * 1024 * 1024) throw new IllegalArgumentException("Invalid input size");
                byte[] nonce = new byte[12]; new SecureRandom().nextBytes(nonce);
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
                c.updateAAD(MAGIC); byte[] encrypted = c.doFinal(data);
                result = new byte[16 + encrypted.length];
                System.arraycopy(MAGIC, 0, result, 0, 4); System.arraycopy(nonce, 0, result, 4, 12);
                System.arraycopy(encrypted, 0, result, 16, encrypted.length);
            } else {
                if (data.length < 32 || data.length > 2 * 1024 * 1024 + 32 || !Arrays.equals(MAGIC, Arrays.copyOf(data, 4))) throw new IllegalArgumentException("Invalid asset");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOfRange(data, 4, 16)));
                c.updateAAD(MAGIC); result = c.doFinal(data, 16, data.length - 16);
            }
            Files.write(out, result);
        } finally { Arrays.fill(key, (byte) 0); }
    }
}
