package dev.utsvpn.android;

import com.jcraft.jsch.Identity;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

final class SshIdentity implements Identity {
    private final PrivateKey signer;
    private final byte[] blob;

    SshIdentity(PrivateKey signer, RSAPublicKey key) {
        this.signer = signer;
        blob = fields(text(getAlgName()), key.getPublicExponent().toByteArray(), key.getModulus().toByteArray());
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    // SSH strings and positive mpints have big-endian length prefixes.
    private static byte[] fields(byte[]... fields) {
        int size = 0;
        for (byte[] field : fields) size += 4 + field.length;
        ByteBuffer buffer = ByteBuffer.allocate(size);
        for (byte[] field : fields) buffer.putInt(field.length).put(field);
        return buffer.array();
    }

    String publicLine() { return publicLine("uts-android"); }

    String publicLine(String comment) {
        return getAlgName() + " " + Base64.getEncoder().encodeToString(blob) + " " + comment;
    }

    @Override public String getAlgName() { return "ssh-rsa"; }
    @Override public String getName() { return "uts-android"; }
    @Override public byte[] getPublicKeyBlob() { return blob.clone(); }
    @Override public boolean setPassphrase(byte[] passphrase) { return false; }
    @Override public boolean isEncrypted() { return false; }
    @Override public void clear() { /* The private key lives in Android Keystore. */ }
    @Override public byte[] getSignature(byte[] data) { return getSignature(data, "rsa-sha2-256"); }

    @Override
    public byte[] getSignature(byte[] data, String algorithm) {
        if (!"rsa-sha2-256".equals(algorithm) && !"rsa-sha2-512".equals(algorithm)) return null;
        try {
            Signature signature = Signature.getInstance(
                    algorithm.equals("rsa-sha2-512") ? "SHA512withRSA" : "SHA256withRSA");
            signature.initSign(signer);
            signature.update(data);
            return fields(text(algorithm), signature.sign());
        } catch (GeneralSecurityException e) {
            return null;
        }
    }
}
