---
paths: ["**/*.java"]
---
# Clean code (Java)

Adapted from the operator's Java clean-code rules. Size, parameter and nesting limits are in `.codespire`.

## Optional
- Dereference with `orElseThrow(...)` and a message that names what is missing, never `get()`.
- `Optional` is never a method or constructor parameter, and never a record component on the wire.
- Chain with `map` and `flatMap` instead of nested `isPresent()` checks.

## Records and classes
- A record for an immutable value: a message, a parameter object, a configuration group.
- A class when it needs mutable state or behaviour beyond its data.

## Exceptions
- Catch a specific exception type. Catching `Exception` or `Throwable` needs a comment saying why.
- A caught exception is handled, rethrown or wrapped. Logging it and carrying on is allowed only for a documented
  best-effort step (enrichment, a label, a cache), and the log line says what was skipped.

## Values
- A magic string or number becomes a `static final` constant or an enum. Allowed literals: `0`, `1`, `""`,
  `true`, `false`.
- Declare a variable where it is first used.

## Streams
- At most 5 chained operations. A longer chain names its intermediate results.
- A lambda longer than one expression becomes a named method.
