---
level: minor
modules: [stapel-recorder, stapel-recorder-testing, stapel-recorder-ui]
---
New: the seam of long recordings (sources and capabilities, a session state machine, a segment journal, a durable per-account outbox of finished files that is one text with a checksum, never written over when it is damaged or cannot be read; deletions and cancels that a full disk refuses are finished later; every noted file says whether it is a segment or the finished track), a scripted fake and a screen. The screen finds a running recording again, asks for the permission through stapel-permissions and leads to the settings after a refusal. No platform records yet: `UnavailableRecorder` is the default and the screen says so.
