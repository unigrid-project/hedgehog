/*
    Unigrid Hedgehog
    Copyright © 2021-2026 Stiftelsen The Unigrid Foundation

    Stiftelsen The Unigrid Foundation (org. nr: 802482-2408)

    This program is free software: you can redistribute it and/or modify it under the terms of the
    addended GNU Affero General Public License as published by the The Unigrid Foundation and
    the Free Software Foundation, version 3 of the License (see COPYING and COPYING.addendum).

    This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
    even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
    GNU Affero General Public License and the addendum for more details.

    You should have received an addended copy of the GNU Affero General Public License with this program.
    If not, see <http://www.gnu.org/licenses/> and <https://github.com/unigrid-project/hedgehog>.
 */

package org.unigrid.hedgehog.command.bootstrap;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.lifecycle.BeforeTry;
import org.unigrid.hedgehog.command.ExitCode;
import org.unigrid.hedgehog.command.HedgehogCli;
import org.unigrid.hedgehog.model.bootstrap.SignatureStatus;
import org.unigrid.hedgehog.model.bootstrap.SnapshotInspector;
import org.unigrid.hedgehog.model.bootstrap.SnapshotSignature;
import org.unigrid.hedgehog.model.crypto.NetworkKey;
import org.unigrid.hedgehog.model.spork.BoardKeysRecordFixture;

public class BootstrapSignTest {
	private static final String KEY = "0123456789abcdef";
	private static final byte[] CONTENT = { 1, 2, 3, 4 };

	private final List<List<Object>> signings = new ArrayList<>();
	private Path snapshot;
	private byte[] handedOver;
	private IOException writeFailure;

	@BeforeTry
	public void beforeTry() {
		signings.clear();
		handedOver = null;
		writeFailure = null;
		snapshot = BootstrapCli.snapshotInMemory();
		BoardKeysRecordFixture.inMemory();
		keyIsTrusted(true);
		signatureIsPresent(false);
		inspectorFinds(SignatureStatus.UNSIGNED, null);
	}

	private void keyIsTrusted(boolean trusted) {
		new MockUp<NetworkKey>() {
			@Mock public /* static */ boolean isTrusted(String privateKey) {
				return trusted;
			}
		};
	}

	private void inspectorFinds(SignatureStatus status, IOException problem) {
		new MockUp<SnapshotInspector>() {
			@Mock public /* static */ SignatureStatus validate(Path path) throws IOException {
				if (problem != null) {
					throw problem;
				}

				return status;
			}
		};
	}

	private void signatureIsPresent(boolean present) {
		final SnapshotSignature signature = BootstrapCli.withoutConstructor(SnapshotSignature.class);

		new MockUp<SnapshotSignature>() {
			@Mock public /* static */ SnapshotSignature read(Path path) {
				return signature;
			}

			@Mock public boolean isPresent() {
				return present;
			}

			/* The one step that signs, cuts the old signature off and writes the new one: the command is to hand
			   it the snapshot as it found it */
			@Mock public /* static */ void signAndReplace(Path path, String privateKeyHex) throws IOException {
				handedOver = Files.readAllBytes(path);

				if (writeFailure != null) {
					throw writeFailure;
				}

				signings.add(List.of(path, privateKeyHex));
			}
		};
	}

	@SneakyThrows
	private void existingSnapshot(byte[] contents) {
		Files.createDirectories(snapshot.getParent());
		Files.write(snapshot, contents);
	}

	private HedgehogCli.Result sign(String... extra) {
		final String[] args = { "sign", "-k", KEY };
		final String[] all = Arrays.copyOf(args, args.length + extra.length);

		System.arraycopy(extra, 0, all, args.length, extra.length);
		return BootstrapCli.run(all);
	}

	private void assertNothingSigned() {
		assertThat(signings, empty());
	}

	@Example
	public void shouldSignAnUnsignedSnapshot() {
		existingSnapshot(CONTENT);
		signatureIsPresent(false);

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(0));
		assertThat(result.out(), containsString("Signed " + snapshot));

		assertThat(signings, equalTo(List.of(List.of(snapshot, KEY))));
	}

	@Example
	public void shouldReportAMissingSnapshot() {
		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(1));
		assertThat(result.err(), containsString("There is no snapshot at " + snapshot));
		assertNothingSigned();
	}

	/* The file system names a snapshot that the user may not read by its path alone, so the line says what failed and
	   why */
	@Example
	public void shouldSayThatTheSnapshotMayNotBeRead() {
		existingSnapshot(CONTENT);
		inspectorFinds(null, new AccessDeniedException(snapshot.toString()));

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(ExitCode.UNUSABLE));
		assertThat(result.err().lines().toList(),
			equalTo(List.of("Cannot access " + BootstrapCli.named(snapshot) + ": permission denied")));
		result.assertNoStackTrace();
		assertNothingSigned();
	}

	@Example
	public void shouldRejectAnUntrustedKey() {
		existingSnapshot(CONTENT);
		keyIsTrusted(false);

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(2));
		assertThat(result.err(), containsString("not one the network trusts"));
		assertNothingSigned();
	}

	@Example
	public void shouldRefuseASnapshotThisBuildCannotRead() {
		existingSnapshot(CONTENT);
		inspectorFinds(null, new IOException("Snapshot is format version 3, this build reads 2"));

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(2));
		assertThat(result.err(), containsString("format version"));
		result.assertNoStackTrace();
		assertNothingSigned();
	}

	@Example
	public void shouldRefuseASnapshotWhoseSignatureDoesNotVerify() {
		existingSnapshot(CONTENT);
		inspectorFinds(SignatureStatus.INVALID, null);

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(2));
		assertThat(result.err(), containsString("does not verify"));
		assertNothingSigned();
	}

	/* A whole signature that does not verify makes the content one not to trust, which no option overrides */
	@Example
	public void shouldRefuseASnapshotWhoseSignatureDoesNotVerifyWhenForcedToo() {
		existingSnapshot(CONTENT);
		inspectorFinds(SignatureStatus.INVALID, null);

		final HedgehogCli.Result result = sign("--force");

		assertThat(result.exitCode(), equalTo(2));
		assertThat(result.err(), containsString("does not verify"));
		assertNothingSigned();
	}

	/* What a signing that was cut short leaves is no signature, so the line says what it is and how to go on */
	@Example
	public void shouldRefuseASnapshotThatEndsInNoWholeSignature() {
		existingSnapshot(CONTENT);
		inspectorFinds(SignatureStatus.MALFORMED, null);

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(ExitCode.UNUSABLE));
		assertThat(result.err().lines().toList(), equalTo(List.of(snapshot + " ends in bytes that are no whole"
			+ " signature, as a signing that was cut short leaves them, pass --force to cut them off and"
			+ " sign")));
		assertNothingSigned();
	}

	@Example
	public void shouldSignASnapshotThatEndsInNoWholeSignatureWhenForced() {
		existingSnapshot(CONTENT);
		inspectorFinds(SignatureStatus.MALFORMED, null);

		final HedgehogCli.Result result = sign("--force");

		assertThat(result.exitCode(), equalTo(0));
		assertThat(result.out(), containsString("Signed " + snapshot));
		assertThat(signings, equalTo(List.of(List.of(snapshot, KEY))));
	}

	@Example
	public void shouldLeaveAnExistingSignatureAlone() {
		existingSnapshot(CONTENT);
		signatureIsPresent(true);

		final HedgehogCli.Result result = sign();

		assertThat(result.exitCode(), equalTo(1));
		assertThat(result.err(), containsString("is already signed, pass --force to replace it"));
		assertNothingSigned();
	}

	/* A replaced signature must not stay behind the content, or the new one would be appended after it. It is cut
	   off by the step that writes the new one, once there is a new one, so the command cuts nothing itself: it hands
	   the snapshot over with the old signature in place, once. */
	@SneakyThrows
	@Property(tries = 30)
	public void shouldLeaveTheOldSignatureToTheStepThatWritesTheNewOne(@ForAll @Size(max = 512) byte[] content,
		@ForAll @Size(max = 256) byte[] oldSignature) {

		final byte[] contents = Arrays.copyOf(content, content.length + oldSignature.length);

		System.arraycopy(oldSignature, 0, contents, content.length, oldSignature.length);
		existingSnapshot(contents);
		signatureIsPresent(true);

		assertThat(sign("--force").exitCode(), equalTo(0));
		assertThat(handedOver, equalTo(contents));
		assertThat(Files.readAllBytes(snapshot), equalTo(contents));
		assertThat(signings, hasSize(1));
	}

	/* A signing that cannot be finished must leave the snapshot with the signature it already has */
	@Example
	@SneakyThrows
	public void shouldKeepTheOldSignatureWhenTheNewOneCannotBeWritten() {
		final byte[] contents = { 1, 2, 3, 4, 9, 9, 9, 9, 9, 9 };

		existingSnapshot(contents);
		signatureIsPresent(true);
		writeFailure = new IOException("No space left on device");

		final HedgehogCli.Result result = sign("--force");

		assertThat(result.exitCode(), not(equalTo(0)));
		assertThat(Files.readAllBytes(snapshot), equalTo(contents));
	}
}
