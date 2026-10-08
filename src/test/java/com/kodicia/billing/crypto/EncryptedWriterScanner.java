package com.kodicia.billing.crypto;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The scanner behind the encrypted-column guard (plain Java, no dependency). Given production sources it finds every
 * class that WRITES ciphertext, i.e. calls an encrypt entry point, and compares them with the writers the registered
 * {@link EncryptedColumn}s declare.
 *
 * <p>
 * The rule, enforced by {@code EncryptedWritersGuardTest}: every production class outside the crypto package that
 * references {@code CredentialsCipher} or {@code AesGcmCodec} (the encrypt entry points) and calls {@code .encrypt(}
 * must be declared as a writer by a registered {@code EncryptedColumn}; and every declared writer must really call
 * encrypt (no stale declarations). A future encrypted column therefore cannot be forgotten: the guard fails until its
 * column is registered, and a registered column is what the re-encryption job rotates.
 */
final class EncryptedWriterScanner {

	/** The encrypt entry points: referencing one of these AND calling {@code .encrypt(} makes a class a writer. */
	static final Set<String> ENTRY_POINTS = Set.of("CredentialsCipher", "AesGcmCodec");

	private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
	private static final Pattern CLASS = Pattern.compile("(?m)^\\s*(?:public\\s+|final\\s+|abstract\\s+)*(?:class|record|enum)\\s+(\\w+)");
	private static final Pattern ENCRYPT_CALL = Pattern.compile("\\.\\s*encrypt\\s*\\(");
	private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
	private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

	/** The result of comparing the writers found in the sources with the declared ones. */
	record Findings(Set<String> undeclared, Set<String> stale) {

		boolean ok() {
			return undeclared.isEmpty() && stale.isEmpty();
		}
	}

	private EncryptedWriterScanner() {
	}

	static String stripComments(String source) {
		String noBlock = BLOCK_COMMENT.matcher(source).replaceAll(" ");
		return LINE_COMMENT.matcher(noBlock).replaceAll("");
	}

	/** Fully qualified names of the classes that call an encrypt entry point; the crypto package itself is exempt. */
	static Set<String> writersIn(Map<String, String> sourcesByPath) {
		Set<String> writers = new TreeSet<>();
		for (Map.Entry<String, String> source : new TreeMap<>(sourcesByPath).entrySet()) {
			String code = stripComments(source.getValue());
			Matcher pkg = PACKAGE.matcher(code);
			Matcher type = CLASS.matcher(code);
			if (!pkg.find() || !type.find()) {
				continue;
			}
			String packageName = pkg.group(1);
			String simpleName = type.group(1);
			if (packageName.equals("com.kodicia.billing.crypto") || simpleName.equals("CredentialsCipher")) {
				continue;
			}
			boolean referencesEntryPoint = ENTRY_POINTS.stream()
					.anyMatch(entry -> Pattern.compile("\\b" + entry + "\\b").matcher(code).find());
			if (referencesEntryPoint && ENCRYPT_CALL.matcher(code).find()) {
				writers.add(packageName + "." + simpleName);
			}
		}
		return writers;
	}

	static Findings compare(Map<String, String> sourcesByPath, Set<String> declaredWriters) {
		Set<String> found = writersIn(sourcesByPath);
		Set<String> undeclared = new TreeSet<>(found);
		undeclared.removeAll(declaredWriters);
		Set<String> stale = new TreeSet<>(declaredWriters);
		stale.removeAll(found);
		return new Findings(undeclared, stale);
	}
}
