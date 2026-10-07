package com.kodicia.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Architecture guard for payment-provider isolation (plain JUnit, no extra dependency). It walks
 * {@code src/main/java} and enforces two rules for every Java source OUTSIDE
 * {@code com/kodicia/billing/transactions/payphone/}:
 *
 * <ol>
 * <li>it never imports {@code com.kodicia.billing.transactions.payphone} (the provider package is only reached through
 * the {@code PaymentGatewayAdapter} port, the {@code GatewayCredentialsRule} port and Spring wiring);</li>
 * <li>its CODE never branches on the Payphone gateway code: the patterns {@code equalsIgnoreCase("PAYPHONE")},
 * {@code .equals("PAYPHONE")} and {@code "PAYPHONE".} are forbidden. Comments, {@code @Schema} example strings and docs
 * text that merely mention Payphone are allowed: only those three patterns are scanned, after comments are removed.</li>
 * </ol>
 *
 * A new provider therefore never forces an edit of shared code, and shared code never grows a provider special case.
 */
public class ProviderIsolationArchitectureTest {

	private static final Path MAIN = Path.of("src/main/java");
	private static final String PROVIDER_DIR = "com/kodicia/billing/transactions/payphone/";
	private static final Pattern PROVIDER_IMPORT = Pattern
			.compile("import\\s+(static\\s+)?com\\.kodicia\\.billing\\.transactions\\.payphone[.;]");
	private static final Pattern PROVIDER_FQN_USE = Pattern
			.compile("com\\.kodicia\\.billing\\.transactions\\.payphone\\.");
	private static final List<Pattern> CODE_BRANCHES = List.of(
			Pattern.compile("equalsIgnoreCase\\(\\s*\"PAYPHONE\"\\s*\\)", Pattern.CASE_INSENSITIVE),
			Pattern.compile("\\.equals\\(\\s*\"PAYPHONE\"\\s*\\)", Pattern.CASE_INSENSITIVE),
			Pattern.compile("\"PAYPHONE\"\\s*\\.", Pattern.CASE_INSENSITIVE));

	@Test
	void noSourceOutsideTheProviderPackageReferencesIt() throws IOException {
		List<String> offenders = new ArrayList<>();
		for (Path file : sharedSources()) {
			String code = stripComments(Files.readString(file));
			if (PROVIDER_IMPORT.matcher(code).find() || PROVIDER_FQN_USE.matcher(code).find()) {
				offenders.add(relative(file));
			}
		}
		assertThat(offenders).as("files outside transactions/payphone that reference the payphone package").isEmpty();
	}

	@Test
	void noSourceOutsideTheProviderPackageBranchesOnThePayphoneCode() throws IOException {
		List<String> offenders = new ArrayList<>();
		for (Path file : sharedSources()) {
			if (matchesCodeBranch(Files.readString(file))) {
				offenders.add(relative(file));
			}
		}
		assertThat(offenders).as("files outside transactions/payphone that hardcode the PAYPHONE code").isEmpty();
	}

	@Test
	void theScannerSeesTheWholeMainTree() throws IOException {
		assertThat(sharedSources()).hasSizeGreaterThan(100);
		try (Stream<Path> all = Files.walk(MAIN)) {
			assertThat(all.filter(p -> relative(p).startsWith(PROVIDER_DIR) && p.toString().endsWith(".java")).count())
					.as("the provider package exists and is excluded from the scan").isGreaterThan(3);
		}
	}

	// ---- the detector itself ----

	@Test
	void codeBranchesAreDetectedButCommentsAndTextAreAllowed() {
		assertThat(matchesCodeBranch("if (\"PAYPHONE\".equalsIgnoreCase(code)) {}")).isTrue();
		assertThat(matchesCodeBranch("if (code.equals(\"PAYPHONE\")) {}")).isTrue();
		assertThat(matchesCodeBranch("code.equalsIgnoreCase( \"payphone\" )")).isTrue();
		assertThat(matchesCodeBranch("// if (\"PAYPHONE\".equalsIgnoreCase(code))")).isFalse();
		assertThat(matchesCodeBranch("/* code.equals(\"PAYPHONE\") */ int x;")).isFalse();
		assertThat(matchesCodeBranch("/** for example Payphone. */ int x;")).isFalse();
		assertThat(matchesCodeBranch("@Schema(example = \"PAYPHONE\") String gatewayCode")).isFalse();
		assertThat(matchesCodeBranch("String url = \"https://x\"; boolean b = code.equals(\"PAYPHONE\");")).isTrue();
	}

	private static boolean matchesCodeBranch(String source) {
		String code = stripComments(source);
		return CODE_BRANCHES.stream().anyMatch(p -> p.matcher(code).find());
	}

	private static List<Path> sharedSources() throws IOException {
		try (Stream<Path> all = Files.walk(MAIN)) {
			return all.filter(p -> p.toString().endsWith(".java")).filter(p -> !relative(p).startsWith(PROVIDER_DIR))
					.toList();
		}
	}

	private static String relative(Path file) {
		return MAIN.relativize(file).toString().replace('\\', '/');
	}

	/** Removes {@code //} and block comments while leaving string and char literals (and text blocks) intact. */
	static String stripComments(String s) {
		StringBuilder out = new StringBuilder(s.length());
		int i = 0;
		int n = s.length();
		while (i < n) {
			char c = s.charAt(i);
			char next = i + 1 < n ? s.charAt(i + 1) : '\0';
			if (c == '/' && next == '/') {
				while (i < n && s.charAt(i) != '\n') {
					i++;
				}
			}
			else if (c == '/' && next == '*') {
				int end = s.indexOf("*/", i + 2);
				i = end < 0 ? n : end + 2;
				out.append(' ');
			}
			else if (s.startsWith("\"\"\"", i)) {
				int end = s.indexOf("\"\"\"", i + 3);
				int stop = end < 0 ? n : end + 3;
				out.append(s, i, stop);
				i = stop;
			}
			else if (c == '"' || c == '\'') {
				out.append(c);
				i++;
				while (i < n && s.charAt(i) != c && s.charAt(i) != '\n') {
					if (s.charAt(i) == '\\' && i + 1 < n) {
						out.append(s.charAt(i++));
					}
					out.append(s.charAt(i++));
				}
				if (i < n && s.charAt(i) == c) {
					out.append(c);
					i++;
				}
			}
			else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}
}
