package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The guard's scanner against synthetic sources: it must catch an unregistered encrypted column. */
class EncryptedWriterScannerTest {

	private static String source(String pkg, String cls, String body) {
		return "package " + pkg + ";\n\nimport com.kodicia.billing.gateways.service.CredentialsCipher;\n\n"
				+ "public class " + cls + " {\n\tprivate final CredentialsCipher cipher;\n" + body + "\n}\n";
	}

	private static final String ENCRYPTING = "\tString f(String s) { return cipher.encrypt(s); }";

	@Test
	void aClassThatEncryptsWithoutBeingDeclaredIsReportedAsUndeclared() {
		Map<String, String> sources = Map.of("a/NewSecretStore.java",
				source("com.kodicia.billing.newfeature", "NewSecretStore", ENCRYPTING));

		EncryptedWriterScanner.Findings findings = EncryptedWriterScanner.compare(sources, Set.of());

		assertThat(findings.undeclared()).containsExactly("com.kodicia.billing.newfeature.NewSecretStore");
		assertThat(findings.stale()).isEmpty();
		assertThat(findings.ok()).isFalse();
	}

	@Test
	void aDeclaredWriterThatEncryptsIsFine() {
		Map<String, String> sources = Map.of("a/Store.java", source("com.kodicia.billing.x", "Store", ENCRYPTING));

		assertThat(EncryptedWriterScanner.compare(sources, Set.of("com.kodicia.billing.x.Store")).ok()).isTrue();
	}

	@Test
	void aDeclaredWriterThatNoLongerEncryptsIsStale() {
		Map<String, String> sources = Map.of("a/Store.java",
				source("com.kodicia.billing.x", "Store", "\tString f(String s) { return cipher.decrypt(s); }"));

		EncryptedWriterScanner.Findings findings = EncryptedWriterScanner.compare(sources,
				Set.of("com.kodicia.billing.x.Store", "com.kodicia.billing.x.Gone"));

		assertThat(findings.undeclared()).isEmpty();
		assertThat(findings.stale()).containsExactly("com.kodicia.billing.x.Gone", "com.kodicia.billing.x.Store");
	}

	@Test
	void decryptingOnlyIsNotWritingCiphertext() {
		Map<String, String> sources = Map.of("a/Reader.java",
				source("com.kodicia.billing.x", "Reader", "\tString f(String s) { return cipher.decrypt(s); }"));

		assertThat(EncryptedWriterScanner.writersIn(sources)).isEmpty();
	}

	@Test
	void commentsAndJavadocMentioningEncryptAreIgnored() {
		Map<String, String> sources = Map.of("a/Doc.java", source("com.kodicia.billing.x", "Doc",
				"\t/** Calls cipher.encrypt(x) later. */\n\t// cipher.encrypt(y)\n\t/* cipher.encrypt(z) */\n\tvoid f() { }"));

		assertThat(EncryptedWriterScanner.writersIn(sources)).isEmpty();
	}

	@Test
	void theCryptoPackageAndTheCipherFacadeAreExempt() {
		Map<String, String> sources = Map.of(
				"c/AesGcmCodec.java", source("com.kodicia.billing.crypto", "AesGcmCodec", ENCRYPTING),
				"g/CredentialsCipher.java", source("com.kodicia.billing.gateways.service", "CredentialsCipher", ENCRYPTING));

		assertThat(EncryptedWriterScanner.writersIn(sources)).isEmpty();
	}

	@Test
	void usingTheCodecDirectlyIsDetectedToo() {
		String code = "package com.kodicia.billing.sneaky;\n\nimport com.kodicia.billing.crypto.AesGcmCodec;\n\n"
				+ "class Sneaky {\n\tAesGcmCodec codec;\n\tString f(String s) { return codec.encrypt(s); }\n}\n";

		assertThat(EncryptedWriterScanner.writersIn(Map.of("s/Sneaky.java", code)))
				.containsExactly("com.kodicia.billing.sneaky.Sneaky");
	}

	@Test
	void anEncryptCallOnSomethingThatIsNotACipherIsNotAWriter() {
		String code = "package com.kodicia.billing.other;\n\nclass Other {\n\tString f(Vault v, String s) { return v.encrypt(s); }\n}\n";

		assertThat(EncryptedWriterScanner.writersIn(Map.of("o/Other.java", code))).isEmpty();
	}
}
