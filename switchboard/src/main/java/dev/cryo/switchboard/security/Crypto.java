package dev.cryo.switchboard.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/** SHA-256 and Ed25519, straight from the JDK (no extra dependencies). */
public final class Crypto {
	private Crypto() {}

	public static String sha256(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	public static String sha256(String text) {
		return sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	public static PublicKey publicKey(String base64) throws GeneralSecurityException {
		return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
	}

	public static PrivateKey privateKey(String base64) throws GeneralSecurityException {
		return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
	}

	public static byte[] sign(PrivateKey key, byte[] data) throws GeneralSecurityException {
		Signature s = Signature.getInstance("Ed25519");
		s.initSign(key);
		s.update(data);
		return s.sign();
	}

	public static boolean verify(PublicKey key, byte[] data, byte[] signature) {
		try {
			Signature s = Signature.getInstance("Ed25519");
			s.initVerify(key);
			s.update(data);
			return s.verify(signature);
		} catch (GeneralSecurityException e) {
			return false;
		}
	}
}
