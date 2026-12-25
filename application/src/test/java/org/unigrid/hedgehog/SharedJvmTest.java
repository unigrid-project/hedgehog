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

package org.unigrid.hedgehog;

import com.tngtech.archunit.ArchConfiguration;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import net.jqwik.api.Example;
import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.not;

/* The classes of shared-jvm.txt run after each other in one JVM. A fake outlives the class that installs it, so one of
   them with a fake could fail the next class, or let it pass where it should fail. The log level of the application
   outlives it as well, and the next class may look for a warning that is no longer logged. */
public class SharedJvmTest {
	private static List<String> listed() throws IOException {
		try (var list = SharedJvmTest.class.getResourceAsStream("/shared-jvm.txt")) {
			return new String(list.readAllBytes(), StandardCharsets.UTF_8).lines()
				.filter(line -> !line.startsWith("#"))
				.map(line -> line.replace(".java", "").replace('/', '.')).toList();
		}
	}

	private static JavaClasses tests() throws URISyntaxException {
		/* Reading the tests is enough, as no class of the node itself installs a fake */
		ArchConfiguration.get().setResolveMissingDependenciesFromClassPath(false);

		final Path here = Path.of(SharedJvmTest.class.getResource("SharedJvmTest.class").toURI());

		return new ClassFileImporter().importPath(here.getParent());
	}

	@Example
	public void shouldListOnlyClassesThatExist() throws Exception {
		final JavaClasses tests = tests();

		assertThat(listed(), not(empty()));
		assertThat(listed().stream().filter(name -> !tests.contain(name)).toList(), empty());
	}

	/* Neither the class nor any helper that it uses, however far down */
	@Example
	public void shouldListNoClassThatInstallsAFakeOrSetsTheLogLevel() throws Exception {
		final List<String> listed = listed();

		noClasses().that(describe("share a JVM", type -> listed.contains(type.getName())))
			.should().transitivelyDependOnClassesThat().haveNameMatching("mockit\\..*|.*\\.ApplicationLogLevel")
			.check(tests());
	}
}
