---
level: patch
modules: [stapel-glass]
---
Glass: a surface samples a capture only when every capture around it is also around that capture's
content, so glass in one capture can no longer sample a sibling capture whose glass samples back (the
same native loop as self-sampling). A page's floating bar beside its own capture still samples it.
