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

package org.unigrid.hedgehog.command.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.core.Response;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.SneakyThrows;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AddLifecycleHook;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.lifecycle.PropagationMode;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import org.unigrid.hedgehog.command.util.RestCommandFixture;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Request;
import org.unigrid.hedgehog.command.util.RestCommandFixture.Result;
import org.unigrid.hedgehog.jqwik.MockitHook;
import org.unigrid.hedgehog.model.network.Node;

@AddLifecycleHook(value = MockitHook.class, propagateTo = PropagationMode.ALL_DESCENDANTS)
public class NodeListTest {
	private static final Request LISTING = new Request(HttpMethod.GET, "/node", Optional.empty(), Optional.empty());
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/* Writing a node as JSON, as the answers here are written, asks whether it is this machine, which depends on the
	   network interfaces it has */
	@BeforeContainer
	private static void installFakes() {
		new MockUp<Node>() {
			@Mock public boolean isMe() {
				return false;
			}
		};
	}

	@Provide
	public Arbitrary<Set<Node>> nodes() {
		final Arbitrary<Integer> octet = Arbitraries.integers().between(0, 255);

		return Combinators.combine(octet, octet, octet, octet, Arbitraries.integers().between(1, 65535))
			.as((a, b, c, d, port) -> Node.builder().address(new InetSocketAddress("%d.%d.%d.%d"
				.formatted(a, b, c, d), port)).build()).set().ofMaxSize(5);
	}

	@SneakyThrows
	@Property(tries = 30)
	public void printsTheNodesAsJson(@ForAll("nodes") Set<Node> nodes) {
		final String body = MAPPER.writeValueAsString(nodes);
		final Result result = RestCommandFixture.run(new NodeList(), Response.ok(body).build());

		assertThat(result.request(), equalTo(Optional.of(LISTING)));
		assertThat(MAPPER.readTree(result.out()), equalTo(MAPPER.readTree(body)));
		assertThat(result.err(), equalTo(""));
	}

	@Example
	@SneakyThrows
	public void printsANodeThatDoesNotResolveAmongTheOthers() {
		final Node unresolved = Node.builder().address(InetSocketAddress.createUnresolved("no-such-host.invalid", 52883))
			.build();
		final Result result = RestCommandFixture.run(new NodeList(),
			Response.ok(MAPPER.writeValueAsString(Set.of(unresolved))).build());

		assertThat(result.out(), containsString("no-such-host.invalid:52883"));
		assertThat(result.err(), equalTo(""));
	}

	/* Only the node that holds the links knows whether a node is connected, and only that node knows whether a node
	   is itself, so both are printed as it sent them and not made again on this machine */
	@Example
	@SneakyThrows
	public void printsWhatTheNodeSaysOfEachNodeAsItSentIt() {
		final String body = "[{\"address\":\"45.9.9.16:1234\",\"details\":{\"protocols\":null,\"version\":0},"
			+ "\"nsPing\":0,\"me\":true,\"connected\":true}]";
		final Result result = RestCommandFixture.run(new NodeList(), Response.ok(body).build());

		assertThat(MAPPER.readTree(result.out()).path(0).path("connected"), equalTo(BooleanNode.TRUE));
		assertThat(MAPPER.readTree(result.out()), equalTo(MAPPER.readTree(body)));
		assertThat(result.err(), equalTo(""));
	}

	@Example
	public void printsAnEmptyListWhenThereAreNoNodes() {
		final Result result = RestCommandFixture.run(new NodeList(), Response.noContent().build());

		assertThat(result.request(), equalTo(Optional.of(LISTING)));
		assertThat(result.out().lines().toList(), equalTo(List.of("[]")));
	}
}
