---
level: minor
modules: [stapel-chat-ui]
---
Chat: `ChatPerson.subtitle` — an optional short line the app adds after the name in a group bubble's author
line ("Ana Lima · unit 22"), drawn in the meta colour; a long name ellipsizes first. Null or blank draws the
name alone, as before. Quotes, typing and list previews keep the name only. The author line is
`ChatTestTags.author(messageId)`. Source-compatible; the constructor gains a defaulted parameter (binary change).
