---
level: minor
modules: [stapel-navigation]
---
Navigation: a push of the route already on top changes nothing, so a double tap opens a screen once.

Upgrade: `Navigator.navigate` has a new parameter, `duplicate` (an implementation of `Navigator`, such
as a recording fake, adds it), and so has `NavCommand.Push`. A screen that opens the same route with the
same arguments on top of itself passes `duplicate = true`.
