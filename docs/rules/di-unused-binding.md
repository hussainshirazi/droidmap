# di-unused-binding

Default: **warning**. A binding whose type nothing in the project asks for: a `@Provides` or `@Binds` (Hilt, Dagger, Metro, kotlin-inject), a class's `@ContributesBinding` (Metro, Anvil), or a Koin `single`, `factory` or `scoped` definition.

A type counts as asked for when an `@Inject` or `@AssistedInject` constructor takes it (a Metro or kotlin-inject `@Inject` class, a contributed class and a Koin Annotations class too), an `@Inject` field or method does, another provider takes it (a `@Binds` its implementation), or a component, graph, entry point or contributed interface hands it out. `Provider<T>`, `Lazy<T>`, `Optional<T>` and `() -> T` ask for `T`. Requests in tests count. For Koin: `get()`, `inject()`, `koinInject()`, `getAll()` and a constructor or function a `get()` is passed to.

## Why it matters

A binding nothing asks for is dead code that still runs its setup checks, adds to the build and to the graph, and misleads: the next developer assumes that changing it changes something. Often it is the leftover of a refactoring, such as a `@Binds` to an interface everybody now injects as the implementation, a DAO provider kept after its feature went, or a whole module left behind after moving from Hilt to Koin.

## How to fix

Remove the binding (for a contributed class, the `@ContributesBinding`, not the class, which may still be bound in another way). If something droidmap cannot see asks for it, keep it and accept the finding into the baseline (`droidmap check --update-baseline`).

droidmap does not report:

- multibindings (`@IntoSet`, `@IntoMap`, `@ElementsIntoSet`, `@ContributesIntoSet`, `@ContributesIntoMap`): a set or map is asked for as a whole;
- bindings in test source sets and `@TestInstallIn` modules;
- a binding with a qualifier that no request in app code carries: generated code (KSP, Anvil) or a library asks for those;
- types droidmap cannot match exactly: function types, type aliases, generic types asked for with a type variable;
- Koin definitions bound to a library's type (`single<Interceptor> { }`, `bind<Interceptor>()`), and every Koin definition when a `get()` somewhere can't be typed;
- anything annotated `@Suppress("unused")`.

Code a library or generated code ships is not read, so a binding only they ask for is reported.
