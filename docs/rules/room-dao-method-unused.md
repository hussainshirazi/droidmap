# room-dao-method-unused

Default: **warning**. A Room DAO method (`@Query`, `@Insert`, `@Update`, `@Delete`, `@Upsert`, `@RawQuery` or `@Transaction`) whose name no app code refers to. The finding says when tests call it.

## Why it matters

Room generates and compiles every DAO method, and checks each query against the schema: a query nobody runs still has to be kept valid through every migration, and still looks like a supported way to read the data. When only tests call it, the tests exercise code users never run.

## How to fix

Remove the method. If tests need it, annotate it `@VisibleForTesting`, which droidmap leaves alone; so does `@Suppress("unused")`.

The check is by name: a call through another class's method of the same name, or through a function reference, counts as a use, so it misses some unused methods rather than report used ones. Overrides are left alone, and a Java `getItems()` counts as used when Kotlin reads it as `items`.
