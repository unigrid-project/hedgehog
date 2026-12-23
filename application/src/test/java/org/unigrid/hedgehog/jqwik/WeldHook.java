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

package org.unigrid.hedgehog.jqwik;

import com.evolvedbinary.j8fu.function.TriConsumer;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.inject.Inject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import mockit.Mock;
import mockit.MockUp;
import net.jqwik.api.lifecycle.AroundContainerHook;
import net.jqwik.api.lifecycle.AroundPropertyHook;
import net.jqwik.api.lifecycle.ContainerLifecycleContext;
import net.jqwik.api.lifecycle.PropertyExecutionResult;
import net.jqwik.api.lifecycle.PropertyExecutor;
import net.jqwik.api.lifecycle.PropertyLifecycleContext;
import org.apache.commons.lang3.StringUtils;
import org.awaitility.Awaitility;
import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.jboss.weld.environment.se.events.ContainerInitialized;
import org.unigrid.hedgehog.command.Daemon;
import org.unigrid.hedgehog.model.cdi.ProtectedInterceptor;
import org.unigrid.hedgehog.model.util.Reflection;

public class WeldHook implements AroundContainerHook, AroundPropertyHook {
	private static final int AROUND_PROPERTY_PROXIMITY = -15;

	/* The network tests share a runner with as many forks as it has cores, and a QUIC handshake there can
	   take longer than Awaitility's default of ten seconds. */
	private static final Duration AWAIT_TIMEOUT = Duration.ofMinutes(1);

	/* What the tests wait for mostly happens within a few milliseconds, and some of them wait hundreds of times */
	private static final Duration POLL = Duration.ofMillis(20);

	static {
		Awaitility.setDefaultTimeout(AWAIT_TIMEOUT);
		Awaitility.setDefaultPollDelay(POLL);
		Awaitility.setDefaultPollInterval(POLL);
	}

	private boolean findScan(Class<?> clazz) {
		final WeldSetup weldSetup = clazz.getAnnotation(WeldSetup.class);

		if (Objects.nonNull(weldSetup)) {
			return weldSetup.scan();
		}

		return true;
	}

	private <T extends Collection> List<Class<?>> findWeldClasses(Object instance, Class<?> clazz,
		Function<WeldSetup, T> supplier) {
		final Set<Class<?>> beans = new HashSet<>();
		final WeldSetup weldSetup = clazz.getAnnotation(WeldSetup.class);

		if (Objects.nonNull(weldSetup)) {
			beans.addAll(supplier.apply(weldSetup));
		}

		return new ArrayList<>(beans);
	}

	private WeldContainer createOrGetWeld(String name, PropertyLifecycleContext context) {
		WeldContainer instance = WeldContainer.instance(name);

		if (Objects.isNull(instance)) {
			final List<Class<?>> weldClasses = findWeldClasses(context.testInstance(),
				context.containerClass(), w -> List.of(w.value())
			);

			final List<Extension> extensionClasses = findWeldClasses(context.testInstance(),
				context.containerClass(), w -> List.of(w.extensions())
			).stream().map(c -> {
				try {
					return (Extension) c.getDeclaredConstructor().newInstance();
				} catch (IllegalAccessException | InstantiationException | InvocationTargetException
					| NoSuchMethodException ex) {

					throw new IllegalArgumentException("Unable to instantiate extension type", ex);
				}
			}).collect(Collectors.toList());

			/* Discovery finds the Daemon, which would download the latest published snapshot into every container. */
			new MockUp<Daemon>() {
				@Mock
				void start(ContainerInitialized event) { }
			};

			final Weld weldInitializer = new Weld(name)
				.beanClasses(weldClasses.toArray(new Class<?>[0]))
				.extensions(extensionClasses.toArray(new Extension[0]));

			if (findScan(context.containerClass())) {
				instance = weldInitializer.enableDiscovery()
					.interceptors(ProtectedInterceptor.class)
					.initialize();
			} else {
				instance = weldInitializer.disableDiscovery()
					.disableDiscovery()
					.initialize();
			}
		}

		return instance;
	}

	private Type getGenericType(Field f) {
		return ((ParameterizedType) f.getGenericType()).getActualTypeArguments()[0];
	}

	private List<Field> forEachInjectionPoint(Type type, Field field, PropertyLifecycleContext context,
		BiConsumer<Type, Field> consumer) {

		final List<Field> lists = new ArrayList<>();

		if (field.isAnnotationPresent(Inject.class)) {
			field.setAccessible(true);

			if (List.class.equals(type)) {
				lists.add(field);
			} else if (Instance.class.equals(type)) {
				consumer.accept(getGenericType(field), field);
			} else {
				consumer.accept(type, field);
			}
		}

		return lists;
	}

	private static int instancesOf(Field field, Class<?> clazz) {
		return Optional.ofNullable(clazz.getAnnotation(Instances.class))
			.orElseGet(() -> field.getAnnotation(Instances.class)).value();
	}

	private void forEachListInjectionPoint(List<Field> fields, PropertyLifecycleContext context,
		TriConsumer<List<Object>, Type, Field> consumer) {

		try {
			for (Field f : fields) {
				/* Only inject on the first run or if empty - otherwise we assume everything is injected */
				if (List.class.equals(f.getType()) && f.isAnnotationPresent(Inject.class)
					&& Objects.isNull(f.get(context.testInstance()))) {

					if (!f.isAnnotationPresent(Instances.class)) {
						throw new IllegalStateException("Lists require an instances annotation.");
					}

					final List<Class<?>> weldClasses = findWeldClasses(context.testInstance(),
						context.containerClass(), w -> List.of(w.value())
					);

					final List<Object> instances = new ArrayList();
					f.set(context.testInstance(), instances);

					for (int i = 0; i < instancesOf(f, context.containerClass()); i++) {
						consumer.accept(instances, getGenericType(f), f);
					}
				}
			}
		} catch (ClassCastException | IllegalAccessException ex) {
			ex.printStackTrace();
		}
	}

	private Object inject(PropertyLifecycleContext context, Type type, Field field, String containerSuffix) {
		final String name = context.containerClass().getSimpleName() + containerSuffix;
		final WeldContainer instance = createOrGetWeld(name, context);
		NamedCDIProvider.NAME_REFERENCE.set(name);

		try {
			final Object obj = instance.select(type).get();

			if (Objects.nonNull(field)) {
				field.set(context.testInstance(), obj);
			}

			return obj;

		} catch (IllegalAccessException ex) {
			ex.printStackTrace();
			throw new IllegalStateException("Injection failed.");
		}
	}

	@Override
	public PropertyExecutionResult aroundProperty(PropertyLifecycleContext context, PropertyExecutor property) {
		final Set<Field> fields = Reflection.getDeclaredFieldsWithParents(context.testInstance().getClass());

		fields.stream().forEach(f -> {
			final List<Field> listFields = forEachInjectionPoint(f.getType(), f, context, (type, field) -> {
				inject(context, type, field, StringUtils.EMPTY);
			});

			forEachListInjectionPoint(listFields, context, (instances, type, field) -> {
				forEachInjectionPoint(type, field, context, (secondaryType, secondaryField) -> {
					instances.add(inject(context, type, null, Integer.toString(instances.size() + 1)));
				});
			});
		});

		return property.execute();
	}

	@Override
	public void beforeContainer(ContainerLifecycleContext context) {
		CDI.setCDIProvider(new NamedCDIProvider());
	}

	@Override
	public int aroundPropertyProximity() {
		return AROUND_PROPERTY_PROXIMITY;
	}
}
