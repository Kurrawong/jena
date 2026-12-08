# SPARQL API Reference

All SHACL-mode property functions use the `luc:` namespace:

```sparql
PREFIX luc: <urn:jena:lucene:index#>
```

This page does not cover the classic `text:query` property function. It remains available
as in upstream Jena.

## Conventions

| Function | Returns | Joins on |
|---|---|---|
| [`luc:query`](#lucquery) | Hits of a search | |
| [`luc:match`](#lucmatch) | Which fields of a hit matched the text query | `?hit` |
| [`luc:nestedMatch`](#lucnestedmatch) | The nested child records the filter selected | `?hit` |
| [`luc:fields`](#lucfields) | Field values of a hit, read from the index | `?hit` |
| [`luc:facet`](#lucfacet) | Value counts for fields | |
| [`luc:config`](#lucconfig) | The index configuration as triples | |
| [`luc:stats`](#lucstats) | Index and field figures as triples | |

- Arguments are fixed in position and number. `luc:query` and `luc:facet` each take one
  optional eighth argument: `after` and `countMode`. The type of an argument never changes
  how the others are read.
- Use `""` for an unused `cqlFilter` or `sortSpec`.
- A field reference is a field IRI. A CQL filter also accepts an `idx:fieldName` (see
  [Naming a field](#naming-a-field)).
- Highlighting is reserved and is not part of any signature.

### Search arguments

`luc:query` and `luc:facet` take the same first arguments, with the same meaning:

| Name | Type | Notes |
|---|---|---|
| `indexSelector` | string literal | Usually `"default"`. Can also be a configured index id or index IRI |
| `fieldSpec` | string literal | `"default"` or a JSON array of field IRIs |
| `queryString` | string literal | Lucene query string. A bare `*` matches all documents |
| `cqlFilter` | string literal | [CQL2-JSON](#cql2-json-filters) object, or `""` |

### `fieldSpec`

- `"default"`: all fields marked for default search
- `'["urn:jena:lucene:field#title","urn:jena:lucene:field#description"]'`: those fields

An unknown field IRI is a query error.

### `queryString`

Lucene's classic
[`QueryParser`](https://lucene.apache.org/core/10_3_1/queryparser/org/apache/lucene/queryparser/classic/package-summary.html#package.description)
parses the string, and hits are scored with BM25. The full classic syntax is available:
phrases, `AND`/`OR`/`NOT`/`+`/`-`, wildcards including leading ones (`*tum`), fuzzy terms
(`learnimg~1`), proximity (`"machine networks"~2`), boosts (`quantum^4`), grouping and
term ranges.

The parser splits the string at whitespace and analyzes each word with the query analyzer
of each target field:

- On a `KEYWORD` field, or a `TEXT` field with a keyword analyzer, each word is one term.
  A value that contains a space matches only if the space is escaped: `A\ 12`.
- Where an analyzer splits one word into pieces, the pieces must occur together and in
  order. `StandardAnalyzer` splits `E45/5326` into `e45` and `5326`.
- Separate words match any of the words.

`text:splitOnWhitespace` and `text:autoGeneratePhraseQueries` change this. See
[Index Resources](03-configuration.md#index-resources).

- Escape the classic parser's syntax characters in user input. An unescaped `/`, as in
  `E45/5326`, starts a regular expression and the search fails.
- Put structured predicates in `cqlFilter`: `=`, ranges, `in`, `between`, spatial
  operators and same-child correlation.
- Put field scoping in `fieldSpec`. A `fieldName:value` prefix in the query string uses
  internal Lucene field names and bypasses field IRIs.

## luc:query

```sparql
(?hit ?entity ?score ?totalHits ?rank ?cursor)
  luc:query (indexSelector fieldSpec queryString cqlFilter sortSpec limit offset after)
```

The subject list is the first 1 to 6 elements of `(?hit ?entity ?score ?totalHits ?rank
?cursor)`, in that order. `?cursor` needs the eighth argument. `?entity` may be a variable
or an IRI to filter on; `?score`, `?totalHits`, `?rank` and `?cursor` must be variables. `(?hit)` alone reads no stored field,
for a query that needs only per-hit rows.

### Arguments

Arguments 1 to 4 are the [search arguments](#search-arguments).

| Position | Name | Type | Notes |
|---|---|---|---|
| 5 | `sortSpec` | string literal | JSON sort object or array, or `""` for relevance order. See [Sort Specs](#sort-specs) |
| 6 | `limit` | integer literal | Page size. `0` gives the default page of 10. A negative value returns every hit from `offset` on |
| 7 | `offset` | integer literal | Hits to skip. Must not be negative, and `offset + limit` must fit in a signed 32-bit integer. With a cursor in `after`, counts from the hit after the cursor |
| 8 | `after` | string literal | Optional. `"*"` starts [cursor paging](#cursor-paging); a hit's `?cursor` continues after that hit. `""` is the same as no eighth argument |

### Return bindings

| Variable | Type | Meaning |
|---|---|---|
| `?hit` | blank node | Join key for the [per-hit functions](#per-hit-functions). Each `luc:query` in a query labels its hits differently |
| `?entity` | IRI | The matched entity |
| `?score` | float | BM25 score. Under a sort spec, `1/(1+rank)`: a position value that a hit keeps on every page |
| `?totalHits` | `xsd:integer` | Matching hits in the whole result set, independent of `limit` and `offset` |
| `?rank` | `xsd:integer` | Position in the whole result set, from 0. With `offset 5` the first hit has rank 5; after a cursor, ranks continue from the cursor's rank |
| `?cursor` | string literal | This hit's cursor. Only with `after` |

Use `?rank` to keep the engine's order where the consumer receives an unordered result,
such as a `CONSTRUCT` graph. Scores can tie: a match-all query (`*`) gives every hit
`1.0`.

### Example

```sparql
(?hit ?entity ?score ?totalHits)
  luc:query ("default" "default" "learning"
    '{"op":"=","args":[{"property":"urn:jena:lucene:field#category"},"Technology"]}'
    '[{"field":"urn:jena:lucene:field#year","order":"desc"},{"field":"urn:jena:lucene:field#title"}]'
    20 0) .
```

### Paging

`limit` and `offset` select a page: `10 10` is the second page of 10.

- `?totalHits` gives the number of pages.
- The cost of a page grows with `offset`. For deep pages, use
  [cursor paging](#cursor-paging).
- Hits that tie on every sort key are in index order, which changes when an entity is
  re-inserted. For a stable order, add the [entity IRI key](#entity-iri) as the last sort
  key, or use cursor paging, which adds it.

### Cursor paging

A cursor marks a hit's place in the result order. Use it to read a long result set page
by page, for an export or an infinite scroll.

1. For the first page, pass `"*"` as `after` and bind `?cursor`.
2. For each next page, pass the last hit's `?cursor` as `after`, with every other argument
   unchanged.
3. A page with fewer hits than `limit` is the last.

```sparql
(?hit ?entity ?score ?totalHits ?rank ?cursor)
  luc:query ("default" "default" "" "" '[{"field":"urn:jena:lucene:field#title"}]' 10 0 "*") .
```

- With `after`, the [entity IRI key](#entity-iri) is added to the sort, so a page boundary
  cannot skip or repeat a hit.
- A cursor is an opaque, URL-safe string, valid only with the `sortSpec`, `queryString`
  and `cqlFilter` it came from.
- A commit can change relevance scores, so a walk in relevance order over a changing index
  can skip or repeat hits. Sort on a field, or on the entity IRI key, for an exact walk.

| Error marker | Cause |
|---|---|
| `[LUC_CURSOR_MALFORMED]` | `after` is not a cursor `luc:query` returned |
| `[LUC_CURSOR_OTHER_SORT]` | `after` comes from a search with a different `sortSpec`; relevance order counts as a different sort |
| `[LUC_ENTITY_SORT_NEEDS_REBUILD]` | The entity IRI key is used on an index built before the key existed; rebuild the index |

## Per-hit functions

`luc:match`, `luc:nestedMatch` and `luc:fields` join to `luc:query` through `?hit`. For
each:

- The object is always `()`.
- The field element is a variable, or a field IRI that keeps only that field.
- A constant value element keeps only that value.
- A field with `idx:stored false` has no value to return.

On a multi-valued field, a field read from doc values (see
[03-configuration.md](03-configuration.md#where-values-are-kept)) gives each distinct value
once, in byte order. A field read from stored fields gives values in indexing order.

### luc:match

```sparql
(?hit ?field ?value ?snippet) luc:match ()
```

One row per field of the hit that matched the text query.

| Variable | Type | Meaning |
|---|---|---|
| `?field` | IRI | The field that matched |
| `?value` | IRI or literal | The first value the query matches, or the first value when no single value matches, as for a phrase across two values. Unbound for a field with `idx:stored false` |
| `?snippet` | literal | Reserved for highlighting |

```sparql
SELECT ?entity ?field ?value WHERE {
  (?hit ?entity) luc:query ("default" '["urn:jena:lucene:field#title"]' "copper" "" "" 10 0) .
  (?hit ?field ?value) luc:match () .
}
```

### luc:nestedMatch

```sparql
(?hit ?record ?field ?value) luc:nestedMatch ()
```

The `idx:nested` child records that the CQL filter selected, and their `idx:stored true`
fields. `?record` is a blank node per child document; when a filter selects two children of
one entity, it shows which values belong together.

Reports where Sarah Jones was the Principal Investigator, with the matching attribution:

```sparql
SELECT ?entity ?record ?field ?value WHERE {
  (?hit ?entity)
    luc:query ("default" "default" ""
      '''{"op":"and","args":[
         {"op":"=","args":[{"property":"urn:jena:lucene:field#attributionRole"},"Principal Investigator"]},
         {"op":"=","args":[{"property":"urn:jena:lucene:field#attributionAgentExact"},"Dr Sarah Jones"]}
       ]}'''
      "" 10 0) .
  (?hit ?record ?field ?value) luc:nestedMatch () .
}
```

- A filter with no nested clause, or only negated nested clauses, returns no rows.
- The rows depend on the records selected, independent of how a clause is written: `=` and
  `in` on the same value, or a clause on an `idx:facetHierarchy` level, return the same
  records.
- At most 100 child records per hit are returned. For a hit with more, a warning is
  logged.

### luc:fields

```sparql
(?hit ?field ?value) luc:fields ()
```

One row per value of each returnable field: `idx:stored true`, with an occurrence on the
shape itself, and a type other than `LATLON`. A variable field element ranges over all of
them. Use one pattern per field for one column per field. It reads from the index, with no
join to the graph, so it suits one or two values for many hits:

```sparql
SELECT ?id WHERE {
  (?hit) luc:query ("default" "default" "" '<CQL2-JSON>' "" 300000 0) .
  (?hit <urn:jena:lucene:field#collarId> ?id) luc:fields () .
}
```

With `luc:match` in the same query, each hit gives every combination of the two functions'
rows. Use different variable names in the two patterns; shared `?field ?value` variables
keep only the pairs both produce.

Each of these is a query error that names the field, raised on the first call:

- a field IRI not configured in any index of the dataset. In a query over two indexes, a
  field of one index gives no rows for the hits of the other.
- a field with `idx:stored false`
- a field that occurs only inside an `idx:nested` block. Use `luc:nestedMatch` for those.
- a read after the index was refreshed under the search (see [Shared Execution](#shared-execution))

## luc:facet

```sparql
(?field ?value ?low ?high ?count)
  luc:facet (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount countMode)
```

The subject list is always five variables. A flat facet row binds `?value`. A range facet
row binds `?low` and `?high`, leaving an open end unbound.

| Position | Name | Type | Notes |
|---|---|---|---|
| 1–3 | | | [Search arguments](#search-arguments) |
| 4 | `facetFields` | string literal | JSON array of field IRIs and range facet objects |
| 5 | `cqlFilter` | string literal | [Search argument](#search-arguments) |
| 6 | `maxValues` | integer literal | Maximum values per field. `0` means all values |
| 7 | `minCount` | integer literal | Minimum count for a value to be returned |
| 8 | `countMode` | string literal | Optional. `"sideways"` (default) or `"drilldown"`. `""` is the same as no eighth argument. See [Count modes](#count-modes) |

### `facetFields`

A flat facet is a field IRI. A range facet is an object with bucket bounds, where `null` is
an open end. One array can hold both:

```json
[
  "urn:jena:lucene:field#category",
  {"field":"urn:jena:lucene:field#year","ranges":[null,2000,2010,2020,null]}
]
```

`"*"` expands to all flat and hierarchical facetable fields. It does not expand to numeric
range facets. A facet spec that matches no field and no hierarchy dimension is an error.

### Count modes

| `countMode` | A field the filter selects on | Every other field |
|---|---|---|
| `"sideways"`, the default | Counted under the filter without that field's own clauses | Counted under the full filter |
| `"drilldown"` | Counted under the full filter | Counted under the full filter |

Use `"sideways"` for a search form: with commodity `cu` or `au` selected, the commodity
facet shows how many records each commodity gives under the other filters, so the user can
add or change values. Use `"drilldown"` for charts and summaries: a selected field's counts
contain only the selected values, and their sum equals `luc:query`'s `?totalHits`.

- The rows do not show which mode a field was counted in; the filter decides it, by the
  rules below.
- To show both kinds of count for a field, add a second `luc:facet` with `"drilldown"`.
- `luc:query` in the same SPARQL query always uses the full filter.

```sparql
(?field ?value ?low ?high ?count)
  luc:facet ("default" "default" "copper"
    '["urn:jena:lucene:field#commodity", "urn:jena:lucene:field#documentType"]'
    '''{"op":"and","args":[
       {"op":"in","args":[{"property":"urn:jena:lucene:field#commodity"},["cu","au"]]},
       {"op":"between","args":[{"property":"urn:jena:lucene:field#year"},1980,1995]}]}'''
    50 1) .
```

Commodity is counted under the text query and the year range. Document type is counted
under the text query, the year range and the commodity selection.

#### Which fields are counted sideways

A requested field is counted sideways, as a **dimension**, when all of these are true:

- At least one top-level clause of the filter is on the field. The top-level clauses are
  the arguments of a top-level `and`, or the filter itself when it is a single clause.
- Each of those clauses is `=` or `in` on a facetable `KEYWORD` field. For a field
  requested as a range facet, `between`, `<`, `<=`, `>` and `>=` also qualify. An `or`
  whose branches all qualify and name the same field also qualifies, such as several
  selected year buckets.
- The field occurs nowhere else in the filter, for example in an `or` with another field
  or in a `not`.
- The field is outside any `idx:nested` scope and is not a level of an
  `idx:facetHierarchy`.
- The clauses compile to one Lucene query in full. An `or` that contains an empty `or`
  does not qualify.

Several clauses on one field form one dimension and are left out together. Every other
clause stays in the filter for all counts. A requested field that is not a dimension is
counted under the full filter, as in `"drilldown"` mode; a hierarchy keeps the drill-down
path the filter gives it.

## Index introspection

```sparql
(?s ?p ?o) luc:config (indexSelector)
(?s ?p ?o) luc:stats  (indexSelector)
```

Both return triples about the index that `indexSelector` selects, as for `luc:query`.

- Each call matches like one triple pattern: each of `?s`, `?p` and `?o` is a variable or a
  constant that restricts the result.
- The subjects are the same nodes in both functions and in every call within one query, so
  calls join through them, blank nodes included.
- A SPARQL property path cannot read their output. For example, `rdf:rest*/rdf:first`
  cannot walk a sequence `sh:path`. Use one call per list cell, or `CONSTRUCT` the output
  and query the result.
- Query errors: an unknown selector, and a selector that is not a literal. Query build
  errors: a subject that is not three elements, and an object that is not one selector.

### luc:config

The index's configuration: every triple reachable from the index resource in the
configuration file, without following `rdf:type`. Only settings written in the file are
returned; the defaults are in [03-configuration.md](03-configuration.md). The index must
set [`text:exposeConfig true`](03-configuration.md#textexposeconfig), otherwise the call is
a query error.

```sparql
PREFIX idx: <urn:jena:lucene:index#>

SELECT ?field ?type WHERE {
  (?field idx:facetable true) luc:config ("default") .
  (?field idx:fieldType ?type) luc:config ("default") .
}
```

`CONSTRUCT { ?s ?p ?o } WHERE { (?s ?p ?o) luc:config ("default") }` returns the whole
configuration.

### luc:stats

Figures about the index's contents, always available. Index figures have the index
resource as subject; field figures have the field IRI. Every value is an `xsd:long`.

| Subject | Predicate | Value |
|---|---|---|
| index | `luc:entityCount` | Live entities |
| index | `luc:documentCount` | Live Lucene documents, including the child documents of `idx:nested` blocks |
| index | `luc:deletedDocumentCount` | Deleted documents not yet merged away |
| index | `luc:segmentCount` | Lucene segments |
| index | `luc:sizeInBytes` | Size of the main index's segment files, without the taxonomy index |
| `TextField`, `KeywordField` | `luc:documentCount` | Documents with at least one term in the field |
| `TextField`, `KeywordField` | `luc:termCount` | Distinct terms. For a keyword field, distinct values |
| `TextField`, `KeywordField` | `luc:tokenCount` | Terms indexed, counting repeats |
| `IntField`, `LongField`, `DoubleField`, `TemporalField`, `LatLonField` | `luc:documentCount` | Documents with at least one value in the field |
| the same | `luc:pointCount` | Points indexed. A `LatLonField` line or polygon is indexed as several triangles, and each triangle counts |

- A field with no indexed values, or declared `idx:indexed false`, reports `0`.
- Field figures include every committed update and the deleted documents not yet merged
  away, so they can exceed what a query finds.
- A field inside an `idx:nested` block counts child records.

Distinct values of each keyword field:

```sparql
SELECT ?field ?values WHERE {
  (?field idx:fieldType idx:KeywordField) luc:config ("default") .
  (?field luc:termCount ?values) luc:stats ("default") .
}
```

## CQL2-JSON Filters

The `property` entry is a field IRI or an `idx:fieldName` (see
[Naming a field](#naming-a-field)).

```json
{
  "op":"and",
  "args":[
    {"op":"=","args":[{"property":"urn:jena:lucene:field#state"},"http://example.org/mining/state/WA"]},
    {"op":"s_intersects","args":[{"property":"urn:jena:lucene:field#location"},{"bbox":[112,-44,154,-10]}]}
  ]
}
```

| Operator | Use for |
|---|---|
| `=` | Exact terms, with no analyzer, on `KEYWORD`, numeric and temporal fields; root-level entity-type pivots |
| `text_query` | `TEXT` fields with an analyzer: typeahead, full-text search, edge-n-gram |
| `like` | Wildcard patterns (`%`, `_`) on `KEYWORD` and `TEXT` fields |
| `t_during`, `t_after` and the other `t_` operators | Time relations on `TEMPORAL` fields; see [Temporal operators](#temporal-operators) |

### `text_query` — analyzer-aware text matching

```json
{"op":"text_query","args":[{"property":"urn:jena:lucene:field#title"},"gold mine"]}
```

- The text is tokenised with the first analyzer found in this order: the field's query
  analyzer, the field's index analyzer, the index-wide analyzer. A `TEXT` field that
  configures no analyzer uses `StandardAnalyzer`.
- One token matches that term. Several tokens match as a phrase. No tokens, for example
  input of only stopwords, matches nothing.
- The field's analyzer decides what the field matches. A mismatch gives an empty result and
  no error. See
  [Choosing an Analyzer for a TEXT Field](03-configuration.md#choosing-an-analyzer-for-a-text-field).
- An edge-n-gram field matches words in the middle of a value only when it declares
  `text:tokenized true`.

### Temporal operators

The fifteen CQL2 temporal operators work on a `TEMPORAL` field and on a
[`PeriodField`](03-configuration.md#periods): `t_after`, `t_before`,
`t_contains`, `t_disjoint`, `t_during`, `t_equals`, `t_finishedBy`, `t_finishes`,
`t_intersects`, `t_meets`, `t_metBy`, `t_overlappedBy`, `t_overlaps`, `t_startedBy` and
`t_starts`. The names are case-sensitive, as the CQL2-JSON schema writes them.

```json
{"op":"t_during","args":[{"property":"urn:jena:lucene:field#publishedOn"},{"interval":["2021-01-01","2021-12-31"]}]}
```

Each operand is the interval of time it covers, in UTC:

| Operand | Interval |
|---|---|
| An `xsd:dateTime` or `xsd:dateTimeStamp` value, or `{"timestamp": "2021-06-30T12:00:00Z"}` | That instant. A value with no timezone is in UTC |
| An `xsd:date` value | Its whole day, at its own offset: `"2021-06-30+10:00"` is `2021-06-29T14:00Z` to `2021-06-30T14:00Z` |
| An `xsd:gYearMonth` or `xsd:gYear` value | Its whole month or year, in UTC |
| A `PeriodField` value | From the start of its start to the end of its end. A missing bound is open |
| `{"date": "2021-06-30"}` | Its whole day, in UTC |
| `{"interval": [start, end]}` | From the start of `start` to the end of `end` |

- An interval end is a date, a timestamp, `".."` or `{"property": …}`. `".."` is an open
  end: before any time as a start, after any time as an end.
- A date as the end of an interval runs to the end of that day. So
  `["2021-01-01", "2021-12-31"]` is the whole year 2021.
- A value of another type, such as `xsd:gMonthDay`, `xsd:time` or a string, covers no
  interval and matches no operator.
- A day ends when the next day starts. So the date `2021-07-01` meets the date
  `2021-06-30`, and `t_after` does not hold between them.

Each operator compares the ends of the two intervals, as OGC 21-065r2 and OWL-Time define
it. `a` is the first operand, `b` the second, `s` the start and `e` the end:

| Operator | True when | Operator | True when |
|---|---|---|---|
| `t_before` | `a.e < b.s` | `t_after` | `a.s > b.e` |
| `t_meets` | `a.e = b.s` | `t_metBy` | `a.s = b.e` |
| `t_overlaps` | `a.s < b.s`, `a.e > b.s`, `a.e < b.e` | `t_overlappedBy` | `a.s > b.s`, `a.s < b.e`, `a.e > b.e` |
| `t_starts` | `a.s = b.s`, `a.e < b.e` | `t_startedBy` | `a.s = b.s`, `a.e > b.e` |
| `t_during` | `a.s > b.s`, `a.e < b.e` | `t_contains` | `a.s < b.s`, `a.e > b.e` |
| `t_finishes` | `a.s > b.s`, `a.e = b.e` | `t_finishedBy` | `a.s < b.s`, `a.e = b.e` |
| `t_equals` | `a.s = b.s`, `a.e = b.e` | `t_disjoint` | `a.e < b.s` or `a.s > b.e` |
| `t_intersects` | `a.s <= b.e` and `a.e >= b.s` | | |

OGC 21-065r2 Table 6 links `T_STARTS` and `T_STARTEDBY` to each other's OWL-Time relation.
The index follows Allen's definitions, which the specification's figure and test data also
use.

Operands:

- Either operand can be the property. `t_contains` with the interval first works.
- Two literals give a constant: the clause is true or false for every entity.
- A property on both sides raises an error. A Lucene query cannot compare two values of
  one document.
- A plain `{"property": …}` operand takes its start and its end from the same value.
- Each property end of an interval is bound separately. So
  `{"interval": [{"property": p}, {"property": p}]}` pairs the start of any value with the
  end of any value. On a single-valued field the two readings give the same result.

Multi-valued fields and missing values:

- An operator is true when one value satisfies it, as for every other positive filter.
  This includes `t_disjoint`: an entity matches when one of its values is disjoint.
- An entity with no value for the property matches no operator, `t_disjoint` included.
  OGC 21-065r2 Requirement 14C makes a predicate on a missing value NULL.
- `{"op":"not","args":[…]}` around an operator matches an entity with no value.

A temporal clause on a field inside `idx:nested` matches the parent. A clause with one
property operand joins the [same-child](#nested-same-child-filters) group, so an `and`
of a temporal clause and a keyword clause on one scope must be true of one child. A clause
whose interval takes its ends from properties binds each end separately.

`=`, `<`, `between` and the other comparisons on a `TEMPORAL` field compare when each
value starts. They accept `{"date": …}` and `{"timestamp": …}` as well as a plain string.
See [Dates](10-suggested-configuration.md#dates).

The operators read a span field that the index writes for each temporal value. An index
built before the span field existed has no spans. Its configuration fingerprint no longer
matches, so startup reports a mismatch. Rebuild the index.

### Nested same-child filters

Clauses on fields of one `idx:nested` scope, within one CQL subtree, match one child
together: a parent matches only when one child satisfies all of them.

```json
{
  "op": "and",
  "args": [
    {"op":"=","args":[{"property":"urn:jena:lucene:field#identifierType"},"company"]},
    {"op":"=","args":[{"property":"urn:jena:lucene:field#identifierValueExact"},"Bellbird"]}
  ]
}
```

This returns only entities with one `schema:identifier` record that has
`propertyID="company"` and `value="Bellbird"`. An entity where one identifier has the type
and another has the value does not match. A `text_query` clause works the same way; for
person names, see [Person names](03-configuration.md#person-names).

A clause in `queryString` and a clause in `cqlFilter` are in different subtrees, so for
same-child matching put both in `cqlFilter`.

### Naming a field

A filter can name a field by its IRI or by its `idx:fieldName`, in `luc:query` and
`luc:facet`. A name that resolves to no field, or a field that is not indexed, raises
`TextIndexException`.

### Clauses that raise an error

Every clause of a filter is applied, or the query is refused with a message that names
the clause. Inside an `or`, one clause that cannot be applied refuses the whole
query.

| Clause | Reason |
|---|---|
| `text_query` or `like` on a numeric, temporal or spatial field | No defined meaning |
| A range operator on a `KEYWORD` field | No order to compare against |
| An operator other than `=` and `<>` on `entityIri` | Only `=` and `<>` are defined for `entityIri` |
| A property that names no field, or a field that is not indexed | Nothing to filter on |
| A `t_` operator on a field that is not `TEMPORAL` or `PERIOD` | The field has no intervals to compare |
| `=`, `<`, `between` or another comparison on a `PeriodField` | A period has two ends. A `t_` operator says which to compare |
| A `t_` operator with a property on both sides | A query cannot compare two values of one document |
| A filter that is not valid JSON, or not CQL2-JSON that the parser accepts | Nothing to apply |

`luc:query` and `luc:facet` raise a refused filter as a `QueryParseException`. Fuseki
answers it with **400 Bad Request**, as for a query that does not parse. Other failures of
the index are still 500 errors.

## Sort Specs

A sort spec is a sort object or an array of them. A sort field is a field IRI; a Lucene
field name is an error.

```json
[
  {"field":"urn:jena:lucene:field#year","order":"desc"},
  {"field":"urn:jena:lucene:field#title"}
]
```

| Key | Values | Default |
|---|---|---|
| `field` | Field IRI, or the [entity IRI key](#entity-iri) | Required |
| `order` | `"asc"` or `"desc"` | `"asc"` |
| `missing` | `"first"` or `"last"`: where entities with no value for the field go | Lucene's placement for a flat sort; `"last"` with a `selector` |
| `selector` | See [Nested Sort Selector](#nested-sort-selector) | None |

Any other key is an error that lists the expected keys; for the key `filter`, the message
names `selector`.

### Sort errors

A sort that the index cannot carry out is a query error:

- an unknown field IRI, including a misspelled [entity IRI key](#entity-iri)
- a field without sort doc values. A `KEYWORD` field needs `idx:sortable`. A numeric or
  temporal field needs `idx:sortable` or `idx:facetable`.
- a `TEXT` or `LatLon` field
- a field that occurs only inside `idx:nested` blocks, without a
  [selector](#nested-sort-selector)

### Entity IRI

The reserved key `urn:jena:lucene:index#entity` sorts by entity IRI. As the last key, it
gives hits that tie on all other keys an order that survives updates and re-inserts:

```json
[
  {"field":"urn:jena:lucene:field#title","missing":"last"},
  {"field":"urn:jena:lucene:index#entity"}
]
```

- It works as any other key: with `"desc"`, alone, or first.
- IRIs compare by code point, as Jena's `ORDER BY STR(?entity)` does, so the two give the
  same order.
- `missing` has no effect. A `selector` is an error.
- On an index that holds documents written before the key existed, a sort by the key or
  cursor paging raises `[LUC_ENTITY_SORT_NEEDS_REBUILD]`. Rebuild the index to fix it.
- The key adds cost to a deep `offset` when many hits tie on the earlier keys.

### Nested Sort Selector

A `selector` sorts by a value from one specific nested child record, here the identifier
value where `identifierType` is `companyID`:

```json
{
  "field":    "urn:jena:lucene:field#identifierValue",
  "selector": {"field":"urn:jena:lucene:field#identifierType","eq":"companyID"},
  "missing":  "last"
}
```

| Key | Meaning |
|-----|---------|
| `field` | The child field to sort on. Must be `idx:sortable`. The nested scope comes from this field |
| `selector.field` | The discriminator field, in the same `idx:nested` block |
| `selector.eq` | The value the discriminator must equal: a string, number or boolean |
| `missing` | Where entities with no matching child go. Default `last` |

- The selector chooses which child supplies the sort key and removes no entities. To
  restrict which entities appear, add a clause to `cqlFilter`; the two can be used
  together.
- When an entity has several matching children, the key is the minimum (ascending) or the
  maximum (descending).
- Without a selector, a sort on a field that also occurs on the parent uses all the
  entity's values: an entity with companyID `C-200` and govID `A-000` sorts on `A-000`.
- A selector on a field that is not nested is an error:
  `Sort selector requires a nested field`.

Configuration for the example:

```turtle
:sampleShape idx:nested [
    idx:joinPath sdo:identifier ;
    idx:property [ idx:field field:identifierType  ; sh:path sdo:propertyID ] ;
    idx:property [ idx:field field:identifierValue ; sh:path sdo:value ] ;
] .

field:identifierType  idx:fieldName "identifierType" ; idx:fieldType idx:KeywordField ;
    idx:facetable true .
field:identifierValue idx:fieldName "identifierValue" ; idx:fieldType idx:KeywordField ;
    idx:sortable true .
```

## Shared Execution

`luc:query`, `luc:facet` and the per-hit functions share one Lucene search when the index,
`fieldSpec`, `queryString`, `cqlFilter` and `sortSpec` match. `luc:facet` applies
`facetFields`, `maxValues` and `minCount` after the shared search.

- A `luc:query` that pages by cursor runs its own search, which `luc:facet` does not share.
- The per-hit functions find their search through `?hit`, so with two `luc:query` patterns
  each `?hit` joins to its own search.
- Entity IRIs, match details, child records and field values are read only when the query
  asks for them, against the index state the search used. The search holds that state
  until `luc:query`'s results are consumed or the query is closed or cancelled.

The query fails with an error that asks for it to be run again when both of these are
true:

- A read happens after the search released its index state, or a later `luc:query` over
  the same search needs more hits than were fetched.
- The index was committed after the search.

## Graph Scoping

Not implemented. Graph scoping is planned as a CQL filter on a reserved multi-valued
`KEYWORD` field, `urn:jena:lucene:field#sourceGraph`, holding every graph read while
indexing the entity's document. The signatures above stay as they are. Design:
[graph filtering target model](2026-04-08-graph-filtering-target-model.md) and
[source graph indexing](2026-07-31_source_graph_indexing_design.md).
