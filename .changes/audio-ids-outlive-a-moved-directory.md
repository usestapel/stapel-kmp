---
level: patch
modules: [stapel-audio, stapel-audio-platform, stapel-chat]
---
Audio: a voice message waiting to be sent is no longer lost when an iOS update moves the app's container. A file storage's id is the place below its directory; ids already stored as absolute paths keep working, and no id reaches outside the directory.

An `AudioStorage` of your own that wraps another one passes the new `located` on (it has a default); code that opened `AudioHandle.id` as a file asks `located` instead.
