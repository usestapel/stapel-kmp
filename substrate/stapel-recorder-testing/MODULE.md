# stapel-recorder-testing — module map

## Provides
- `FakeRecorder` (+ `FakeRecorderSession`, `FakeCapabilities`): `send` drives the state machine as a platform
  would, `finalized()` finishes into the journal when one was given, `refusal` and `answer` script starts, `leave()` is its owner's sign-out.
- `InMemoryRecorderStore`: `failAfter(n)` cuts writes off.

## What not to do
- Never a main dependency of a library.
