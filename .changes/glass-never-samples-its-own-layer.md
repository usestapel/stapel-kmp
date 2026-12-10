---
level: patch
modules: [stapel-glass, stapel-ui-glass]
---
Glass: a glass surface inside the content its backdrop captures draws its opaque fallback, decided by
the layout tree. Glass drawn in a graphics layer of its own there (a glass icon button, a page's actions
under an outer chrome) sampled the capture that contains it and crashed natively (a stack overflow in
Skia, SIGSEGV on Android).
