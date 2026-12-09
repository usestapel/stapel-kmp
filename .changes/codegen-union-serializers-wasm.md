---
level: patch
modules: [stapel-codegen-gradle-plugin, stapel-auth]
---
Generated operations name the serializer of a union body or success type.

- A union is a sealed interface whose serializer is given in `@Serializable(with = …)`; the reflective
  `serializer<T>()` the operations used does not find it on Kotlin/Wasm. In an optimised web build the auth
  operations failed to initialise (`TOTPDisableRequest`), so the sign-in screen could not load capabilities
  and showed "Something went wrong" without a request. Operations now reference `<Union>Serializer` (wrapped
  in `ListSerializer` / `MapSerializer` when the union is an item); stapel-auth is regenerated (`LoginResponse`,
  `LegacyTokenResponse`, `PasswordOtpChangeResponse`, `TOTPDisableRequest`).
