# viewmodel-unused

Default: **warning**. A ViewModel that no screen, fragment or activity gets: no `viewModel()`, `hiltViewModel()`, `koinViewModel()`, `by viewModels()`, `ViewModelProvider(...).get()` or screen parameter is typed with it or a type it extends, and app code names it nowhere outside its own class and its registrations (annotations such as `@ViewModelKey`, DI modules, Koin definitions). The finding says when tests use it.

ViewModels are `@HiltViewModel`s, Koin `viewModel` definitions, and every other class that extends `ViewModel` or `AndroidViewModel`, also through the project's own base classes. Abstract ViewModels and those other ViewModels extend are left out.

## Why it matters

A ViewModel nothing gets never runs, but its dependencies are still bound, built and kept in step with the rest of the app, and its tests keep passing on code users never reach. Usually its screen was removed or rewritten with another ViewModel.

## How to fix

Remove the ViewModel and its registrations (the Hilt or Koin entry, a `@ViewModelKey` binding), and the tests that only test it. `@Suppress("unused")` on the class keeps droidmap quiet if it is kept on purpose.
