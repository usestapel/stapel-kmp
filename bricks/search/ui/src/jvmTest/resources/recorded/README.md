`query.json`: an answer of `GET /search/api/v1/query` with the shape a running backend sends: the same fields, the
stored `card` included, with every value replaced by made-up data. The contract leaves `card` open, so this file is
what holds the default card to the fields that really arrive.
