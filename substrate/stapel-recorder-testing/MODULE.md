# stapel-recorder-testing — module map

## Provides
- `FakeRecorder` (+ `FakeRecorderSession`, `FakeCapabilities`): `send` drives the state machine as a platform
  would, `finalized()` finishes into the journal when one was given, `refusal` and `answer` script starts, `follow(account)` tells it who is
  signed in (unknown hides, another account ends), `leave()` is a sign-out.
- `InMemoryRecorderStore`: `failAfter(n)` cuts writes off.

## What not to do
- Never a main dependency of a library.
