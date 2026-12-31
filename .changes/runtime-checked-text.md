---
level: minor
modules: [stapel-runtime]
---
`Sha256`: a streaming SHA-256 in common code.

For the SDK's own modules (`@InternalStapelApi`): `CheckedText`, a stored text with its SHA-256, so that a changed byte is
noticed on every platform and the damaged text is kept beside a new one. The iOS `DeviceOnlyStore` throws
`NotTextException` for bytes that are no UTF-8. It is an `IllegalStateException`, as was thrown before: nothing changes for
an app.
