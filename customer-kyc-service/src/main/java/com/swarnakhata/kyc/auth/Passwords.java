package com.swarnakhata.kyc.auth;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Salted PBKDF2 password hashing, using only the JDK. */
public final class Passwords {

    private static final String PREFIX = "pbkdf2$";
    private static final int ITERATIONS = 210_000;

    private Passwords() {}

    public static boolean isHashed(String stored) {
        return stored != null && stored.startsWith(PREFIX) && stored.split("\\$").length == 4;
    }

    public static String hash(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return PREFIX + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derive(password, salt, ITERATIONS));
    }

    /** Also accepts old plain-text values, so existing users can still sign in once. */
    public static boolean matches(String password, String stored) {
        if (!isHashed(stored)) return stored != null && stored.equals(password);
        String[] p = stored.split("\\$");
        return MessageDigest.isEqual(Base64.getDecoder().decode(p[3]),
                derive(password, Base64.getDecoder().decode(p[2]), Integer.parseInt(p[1])));
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(password.toCharArray(), salt, iterations, 256))
                    .getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
