---
level: minor
modules: [stapel-recorder, stapel-recorder-testing, stapel-recorder-ui]
---
New: the seam of long recordings (sources and capabilities, a session state machine, a segment journal, a durable per-account outbox of finished files that is one text, never written over when it cannot be read), a scripted fake and a screen. The screen finds a running recording again, asks for the permission through stapel-permissions and leads to the settings after a refusal. No platform records yet: `UnavailableRecorder` is the default and the screen says so.
