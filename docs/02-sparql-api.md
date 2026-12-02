# SPARQL API Reference

All SHACL-mode property functions use the `luc:` namespace:

```sparql
PREFIX luc: <urn:jena:lucene:index#>
```

This page does not cover the classic `text:query` property function. It remains available
as in upstream Jena.

> Note
> [Graph Scoping](#graph-scoping) describes the target API model. Indexing and query
> support for its synthetic graph field is deferred.

## Overview

Rules that apply to every property function:

- The index selector is always the first object argument.
- A field reference is a field IRI. A CQL filter also accepts an `idx:fieldName` (see
  [Naming a field](#naming-a-field)).
- `luc:query` returns `?hit`. Per-hit detail comes from three other property functions
  that join on `?hit`: `luc:match` (which fields matched), `luc:nestedMatch` (the nested
  child records the filter selected) and `luc:fields` (field values).
- Arguments are fixed in position and number. Two optional eighth arguments are the
  exceptions: `after` on `luc:query` and `countMode` on `luc:facet`. The type of an
  argument never changes how the others are read.
- Use `""` for an unused `cqlFilter` or `sortSpec`.
- Highlighting is reserved and is not part of the `luc:query` signature.

## luc:query

### Syntax

```sparql
(?hit ?entity ?score ?totalHits)
  luc:query (indexSelector fieldSpec queryString cqlFilter sortSpec limit offset)

(?hit ?entity ?score ?totalHits ?rank ?cursor)
  luc:query (indexSelector fieldSpec queryString cqlFilter sortSpec limit offset after)
```

The subject list has 1 to 6 elements, in this order:

| Elements | Subject list |
|---|---|
| 1 | `(?hit)` |
| 2 | `(?hit ?entity)` |
| 3 | `(?hit ?entity ?score)` |
| 4 | `(?hit ?entity ?score ?totalHits)` |
| 5 | `(?hit ?entity ?score ?totalHits ?rank)` |
| 6 | `(?hit ?entity ?score ?totalHits ?rank ?cursor)`. Needs the eighth argument, `after` |

- `?score`, `?totalHits`, `?rank` and `?cursor` must be variables. `?entity` may be a
  variable or an IRI to filter on.
- Use `(?hit)` alone when the query needs only `luc:match`, `luc:nestedMatch` or
  `luc:fields` rows. It reads no stored field.
- There is no `?graph` element. See [Graph Scoping](#graph-scoping).

The object list has 7 arguments, or 8 with `after` for [cursor paging](#cursor-paging).

### Arguments

| Position | Name | Type | Required | Notes |
|---|---|---|---|---|
| 1 | `indexSelector` | string literal | Yes | Usually `"default"`. Can also be a configured index id or index IRI |
| 2 | `fieldSpec` | string literal | Yes | `"default"` or a JSON array of field IRIs |
| 3 | `queryString` | string literal | Yes | Lucene query string |
| 4 | `cqlFilter` | string literal | Yes | CQL2-JSON object, or `""` |
| 5 | `sortSpec` | string literal | Yes | JSON sort object or array, or `""`. See [Sort Specs](#sort-specs) |
| 6 | `limit` | integer literal | Yes | Page size. `0` gives the default page of 10. A negative value returns every hit from `offset` on |
| 7 | `offset` | integer literal | Yes | Number of hits to skip. `0` is the first page. Must not be negative. `offset + limit` must fit in a signed 32-bit integer. With a cursor in `after`, counts from the hit after the cursor |
| 8 | `after` | string literal | No | `"*"` starts cursor paging at the first hit. A hit's `?cursor` continues after that hit. `""` is the same as no eighth argument. See [Cursor paging](#cursor-paging) |

### `fieldSpec`

Values:

- `"default"`: all fields marked for default search
- `'["urn:jena:lucene:field#title"]'`
- `'["urn:jena:lucene:field#title","urn:jena:lucene:field#description"]'`

An unknown field IRI is a query error.

### `queryString`

Lucene's classic
[`QueryParser`](https://lucene.apache.org/core/10_3_1/queryparser/org/apache/lucene/queryparser/classic/package-summary.html#package.description)
parses the string. Hits are scored with BM25. The full classic syntax is available:

- phrases
- `AND`, `OR`, `NOT`, `+` and `-`
- wildcards: `quan*`, `qu?ntum`, and leading wildcards such as `*tum`
- fuzzy terms: `learnimg~1`
- proximity: `"machine networks"~2`
- boosts: `quantum^4`
- grouping and term ranges

A bare `*` matches all documents.

The parser splits the string at whitespace. It then analyzes each word with the query
analyzer of each target field:

- On a `KEYWORD` field, or a `TEXT` field with a keyword analyzer, each word is one term.
  A value that contains a space matches only if the space is escaped: `A\ 12`.
- Where an analyzer splits one word into pieces, the pieces must occur together and in
  order. `StandardAnalyzer` splits `E45/5326` into `e45` and `5326`.
- Separate words match any of the words.

`text:splitOnWhitespace` and `text:autoGeneratePhraseQueries` change this. See
[Index Resources](03-configuration.md#index-resources).

Rules:

- Escape the characters that the classic parser reads as syntax when you pass user input
  as plain text. An unescaped `/`, as in `E45/5326`, starts a regular expression and the
  search fails.
- Put structured predicates in `cqlFilter`: `=`, ranges, `in`, `between`, spatial
  operators and same-child correlation.
- Put field scoping in `fieldSpec`. A `fieldName:value` prefix in the query string uses
  internal Lucene field names and bypasses field IRIs.

### Return bindings

| Variable | Type | Meaning |
|---|---|---|
| `?hit` | blank node | Join key for `luc:match`, `luc:nestedMatch` and `luc:fields`. Each `luc:query` in a query labels its hits differently |
| `?entity` | IRI | The matched entity |
| `?score` | float | Lucene relevance score. For a sorted search, `1/(1+rank)`. See [`?score` under a sort spec](#score-under-a-sort-spec) |
| `?totalHits` | `xsd:integer` | Number of matching hits in the whole result set. `limit` and `offset` do not change it |
| `?rank` | `xsd:integer` | Position in the whole result set, from 0. Continues across pages: with `offset 5` the first hit has rank 5. After a cursor, ranks continue from the cursor's rank |
| `?cursor` | string literal | This hit's cursor. Pass it as `after` to get the hits after this one. Only with `after`. See [Cursor paging](#cursor-paging) |

#### When to use `?rank`

Use `?rank` when the consumer receives an unordered result, such as a `CONSTRUCT` graph.
`?rank` increases strictly and gives the engine's order, for relevance order and for a
sort spec. `?score` cannot restore the order, because scores can tie: a match-all query
(`*`) gives every hit the score `1.0`.

#### `?score` under a sort spec

For a sorted search, `?score` is `1/(1+rank)`: the first hit has `1.0`, the second `0.5`,
and so on. It is a position value with no relevance meaning. A hit keeps its score on
every page. Use `?rank` for order.

### Examples

Search all default-search fields:

```sparql
(?hit ?entity ?score)
  luc:query ("default" "default" "machine learning" "" "" 20 0) .
```

Search with a CQL filter:

```sparql
(?hit ?entity ?score ?totalHits)
  luc:query ("default" "default" "learning"
    '{"op":"=","args":[{"property":"urn:jena:lucene:field#category"},"Technology"]}'
    "" 20 0) .
```

Sort by two fields:

```sparql
(?hit ?entity ?score)
  luc:query ("default" "default" "learning" ""
    '[{"field":"urn:jena:lucene:field#year","order":"desc"},{"field":"urn:jena:lucene:field#title"}]'
    10 0) .
```

### Paging

`limit` and `offset` select a page. The second page of 10 hits:

```sparql
(?hit ?entity ?score ?totalHits)
  luc:query ("default" "default" "learning" "" "" 10 10) .
```

- `?totalHits` is the full match count. Use it to calculate the number of pages.
- The cost of a page grows with `offset`. For deep pages, use
  [cursor paging](#cursor-paging).
- Hits that tie on every sort key are in index order. That order changes when an entity
  is re-inserted. For a stable order, add the [entity IRI key](#entity-iri) as the last
  sort key, or use cursor paging, which adds it.

### Cursor paging

A cursor marks a hit's place in the result order; `luc:query` with a cursor in `after`
returns the hits that follow it. Use it to read a long result set page by page, for an
export or an infinite scroll. A results page with page numbers can use `offset`.

1. For the first page, pass `"*"` as `after` and bind `?cursor` as the sixth subject
   element.
2. For each next page, pass the last hit's `?cursor` as `after`, with every other
   argument unchanged.
3. A page with fewer hits than `limit` is the last.

```sparql
SELECT ?entity ?rank ?cursor WHERE {
  (?hit ?entity ?score ?totalHits ?rank ?cursor)
    luc:query ("default" "default" "" "" '[{"field":"urn:jena:lucene:field#title"}]' 10 0 "*") .
} ORDER BY ?rank
```

```sparql
  luc:query ("default" "default" "" "" '[{"field":"urn:jena:lucene:field#title"}]' 10 0
             "<the last hit's cursor>") .
```

- **Order.** With `after`, the [entity IRI key](#entity-iri) is added to the sort, so the
  order is total and a page boundary cannot skip or repeat a hit.
- **Cursors.** A cursor is an opaque, URL-safe string. It is valid only with the
  `sortSpec` it came from, and with any `queryString` and `cqlFilter`.
- **Relevance order.** A commit can change relevance scores, so a walk in relevance order
  over a changing index can skip or repeat hits. Sort on a field, or on the entity IRI
  key, for an exact walk.

Errors start with a marker a client can match:

| Marker | Cause |
|---|---|
| `[LUC_CURSOR_MALFORMED]` | `after` is not a cursor `luc:query` returned |
| `[LUC_CURSOR_OTHER_SORT]` | `after` comes from a search with a different `sortSpec`; relevance order counts as a different sort |
| `[LUC_ENTITY_SORT_NEEDS_REBUILD]` | The entity IRI key is used on an index built before the key existed; rebuild the index |

## luc:match

### Syntax

```sparql
(?hit ?field ?value ?snippet) luc:match ()
```

The object is always `()`. The field element takes a variable or a field IRI. An IRI keeps
only the matches on that field:

```sparql
(?hit field:title ?value) luc:match () .
```

A constant in the value element keeps only that value. This happens when `?field` and
`?value` are shared with a `luc:fields` pattern that is evaluated first.

### Purpose

Use `luc:match` to find which fields of each hit matched the text query. It joins to
`luc:query` through `?hit` and returns one row per matched field.

### Return bindings

| Variable | Type | Meaning |
|---|---|---|
| `?hit` | blank node | Join key from `luc:query` |
| `?field` | IRI | The field IRI that matched. A variable, or a field IRI to filter on |
| `?value` | IRI or literal | The field value the query matched. Unbound for a field with `idx:stored false` |
| `?snippet` | literal | Reserved for highlighting |

On a multi-valued field, `?value` is the first value the query matches. When no single
value matches, for example for a phrase across two values, `?value` is the first value. A
field read from doc values (see
[03-configuration.md](03-configuration.md#where-values-are-kept)) orders its values by
bytes.

### Example

```sparql
SELECT ?entity ?score ?field ?value WHERE {
  (?hit ?entity ?score)
    luc:query ("default" '["urn:jena:lucene:field#title"]' "copper" "" "" 10 0) .
  (?hit ?field ?value) luc:match () .
}
```

## luc:nestedMatch

### Syntax

```sparql
(?hit ?record ?field ?value) luc:nestedMatch ()
```

The object is always `()`. The field element takes a variable or a field IRI. An IRI keeps
only that field's values.

### Purpose

Use `luc:nestedMatch` to find which `idx:nested` child records the CQL filter selected,
and what they contain. It joins to `luc:query` through `?hit`.

It returns only fields declared `idx:stored true` inside the nested block. A field that is
indexed but not stored can be filtered on, but returns no value.

### Return bindings

| Variable | Type | Meaning |
|---|---|---|
| `?hit` | blank node | Join key from `luc:query` |
| `?record` | blank node | Grouping key, one per matching child document |
| `?field` | IRI | Field IRI within the child. A variable, or a field IRI to filter on |
| `?value` | IRI or literal | Field value |

When a filter selects two children of one entity, `?record` shows which values belong to
which child.

### Example

Reports where Sarah Jones was the Principal Investigator, with the matching attribution
from a `prov:qualifiedAttribution` nested block:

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

### Behaviour and limits

- A filter with no nested clause returns no rows.
- A negated nested clause (`{"op":"not",...}`) returns no rows for that clause.
- The rows do not depend on how a clause is written. `=` and `in` on the same value return
  the same records. A clause on an `idx:facetHierarchy` level returns the same records as a
  clause on any other field.
- At most 100 child records per hit are returned. For a hit with more, the first 100 are
  returned and a warning is logged.

## luc:fields

### Syntax

```sparql
(?hit ?field ?value) luc:fields ()
```

The object is always `()`.

### Purpose

Use `luc:fields` to get one or two field values for many hits, such as an identifier for
every hit of a large search. It reads the values from the index, with no join to the
graph. It joins to `luc:query` through `?hit`.

It acts like a triple pattern with `?hit` as subject, with one row per value. A variable in
the field element ranges over every returnable root field. A field IRI selects one field.
Use one pattern per field to get one column per field. With `?hit` unbound, it returns
rows for every hit of the search.

A returnable root field has `idx:stored true` and an occurrence on the shape itself. A
field that occurs only inside an `idx:nested` block is not returnable. `LATLON` fields are
not returned.

### Return bindings

| Variable | Type | Meaning |
|---|---|---|
| `?hit` | blank node | Join key from `luc:query` |
| `?field` | IRI | A variable, or the field IRI to return |
| `?value` | IRI or literal | One value. A constant keeps only that value |

The values are the terms `luc:match` returns for the same field. A multi-valued field
gives one row per value. A field read from doc values gives each distinct value once, in
byte order. A field read from stored fields gives values in indexing order.

### Example

The identifier of every hit of a filtered search:

```sparql
PREFIX luc:   <urn:jena:lucene:index#>
PREFIX field: <https://example.org/field#>

SELECT ?id WHERE {
  (?hit) luc:query ("default" "default" "" '<CQL2-JSON>' "" 300000 0) .
  (?hit field:collarId ?id) luc:fields () .
}
```

### With luc:match

`luc:fields` and `luc:match` both join on `?hit`, so each hit gives every combination of
its `luc:match` rows and its `luc:fields` rows. Use different variable names in the two
patterns. If both use `(?hit ?field ?value)`, they also join on `?field` and `?value` and
keep only the pairs that both produce.

### Errors

Each of these is a query error that names the field. The error is raised on the first
call.

- a field IRI not configured in any index of the dataset. In a query over two indexes, a
  field of one index gives no rows for the hits of the other.
- a field with `idx:stored false`
- a field that occurs only inside an `idx:nested` block. Use `luc:nestedMatch` for those.
- a read after the index was refreshed under the search (see [Shared Execution](#shared-execution))

## luc:facet

### Syntax

```sparql
(?field ?value ?low ?high ?count)
  luc:facet (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount)

(?field ?value ?low ?high ?count)
  luc:facet (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount countMode)
```

The subject list is always five variables. Flat facet rows bind `?value` and leave `?low`
and `?high` unbound. Range facet rows bind `?low` and `?high`; an open end of a range is
unbound.

The object list has 7 arguments, or 8 with `countMode`.

### Arguments

| Position | Name | Type | Required | Notes |
|---|---|---|---|---|
| 1 | `indexSelector` | string literal | Yes | Usually `"default"` |
| 2 | `fieldSpec` | string literal | Yes | `"default"` or a JSON array of field IRIs for the search |
| 3 | `queryString` | string literal | Yes | Lucene query string |
| 4 | `facetFields` | string literal | Yes | JSON array of field IRIs and range facet objects |
| 5 | `cqlFilter` | string literal | Yes | CQL2-JSON object, or `""` |
| 6 | `maxValues` | integer literal | Yes | Maximum values per field. `0` means all values |
| 7 | `minCount` | integer literal | Yes | Minimum count for a value to be returned |
| 8 | `countMode` | string literal | No | `"sideways"` (default) or `"drilldown"`. `""` is the same as no eighth argument. See [Count modes](#count-modes) |

### `facetFields`

A flat facet is a field IRI:

```json
["urn:jena:lucene:field#category","urn:jena:lucene:field#author"]
```

A range facet is an object:

```json
[
  {"field":"urn:jena:lucene:field#year","ranges":[null,2020,2023,null]}
]
```

One array can hold both flat and range facets.

`"*"` expands to all flat and hierarchical facetable fields. It does not expand to numeric
range facets.

### Count modes

`luc:facet` counts in one of two modes:

| `countMode` | A field the filter selects on | Every other field |
|---|---|---|
| `"sideways"`, the default | Counted under the filter without that field's own clauses | Counted under the full filter |
| `"drilldown"` | Counted under the full filter | Counted under the full filter |

Use `"sideways"` for a search form. With commodity `cu` or `au` selected, the commodity
facet shows how many records each commodity gives under the other filters, so the user
can add or change values.

Use `"drilldown"` for charts and summaries of the result set. A selected field's
drill-down counts contain only the selected values, and their sum equals what `luc:query`
returns.

- For a field that the filter does not select on, the two modes give the same counts.
- In sideways mode, a selected field's counts do not add up to `luc:query`'s `?totalHits`.
- The rows do not show the mode a field was counted in. The rules in
  [Which fields are counted sideways](#which-fields-are-counted-sideways) decide it from the
  filter alone.
- To show both kinds of count for a field, add a second `luc:facet` with `"drilldown"` to
  the same query.
- The count mode does not change `luc:query` in the same SPARQL query. Its hits and
  `?totalHits` use the full filter.

```sparql
(?field ?value ?low ?high ?count)
  luc:facet (
    "default"
    "default"
    "copper"
    '["urn:jena:lucene:field#commodity", "urn:jena:lucene:field#documentType"]'
    '''{"op":"and","args":[
       {"op":"in","args":[{"property":"urn:jena:lucene:field#commodity"},["cu","au"]]},
       {"op":"between","args":[{"property":"urn:jena:lucene:field#year"},1980,1995]}]}'''
    50
    1
  ) .
```

In this example, commodity is counted under the text query and the year range. Document
type is counted under the text query, the year range and the commodity selection. The
counts are equal to one `"drilldown"` call per selected field, with that field's clauses
removed from the filter.

#### Which fields are counted sideways

A requested field is counted sideways, as a **dimension**, when all of these conditions
are true:

- At least one top-level clause of the filter is on the field. The top-level clauses are
  the arguments of a top-level `and`, or the filter itself when it is a single clause.
- Each of those clauses is `=` or `in` on a facetable `KEYWORD` field. For a field
  requested as a range facet, `between`, `<`, `<=`, `>` and `>=` also qualify. An `or`
  whose branches all qualify and name the same field also qualifies, such as several
  selected year buckets.
- The field occurs nowhere else in the filter, for example in an `or` with another field
  or in a `not`.
- The field is not in an `idx:nested` scope and is not a level of an
  `idx:facetHierarchy`.
- The clauses compile to one Lucene query in full. An `or` that contains an empty `or`
  does not qualify.

Several clauses on one field form one dimension and are left out together. All other
clauses stay in the base filter, which applies to all counts: text and spatial clauses,
`like`, `<>`, `not`, an `or` across fields, `entityIri`, and clauses on fields that were
not requested.

A requested field that is not a dimension is counted under the full filter, as in
`"drilldown"` mode. This includes a field in an `or` with another field, hierarchy
dimensions (with the drill-down path the filter gives them) and fields in an `idx:nested`
scope.

### Examples

Flat facets:

```sparql
(?field ?value ?low ?high ?count)
  luc:facet ("default" "default" "learning" '["urn:jena:lucene:field#category"]' "" 10 0) .
```

Range facets:

```sparql
(?field ?value ?low ?high ?count)
  luc:facet ("default" "default" "*"
    '[{"field":"urn:jena:lucene:field#year","ranges":[null,2000,2010,2020,null]}]'
    "" 20 0) .
```

## luc:config

### Syntax

```sparql
(?s ?p ?o) luc:config (indexSelector)
```

### Purpose

Use `luc:config` to find an index's fields and what each field supports. It returns the
selected index's configuration as triples. The index must set
[`text:exposeConfig true`](03-configuration.md#textexposeconfig). Otherwise the call is a
query error.

The result is every triple reachable from the index resource in the configuration file,
without following `rdf:type`. Only settings written in the file are returned. The defaults
are in the tables of [03-configuration.md](03-configuration.md).

### Arguments

| Position | Meaning |
|---|---|
| `indexSelector` | The index, as for `luc:query` |

### Subject elements

Each of `?s`, `?p` and `?o` is a variable or a constant. The call matches like one triple
pattern over the configuration, so a constant restricts the result. Blank nodes are the
same in every call within one query, so several calls can join through them.

### Examples

The whole configuration as RDF:

```sparql
PREFIX luc: <urn:jena:lucene:index#>

CONSTRUCT { ?s ?p ?o } WHERE { (?s ?p ?o) luc:config ("default") }
```

The facetable fields and their types:

```sparql
PREFIX luc: <urn:jena:lucene:index#>
PREFIX idx: <urn:jena:lucene:index#>

SELECT ?field ?type WHERE {
  (?field idx:facetable true) luc:config ("default") .
  (?field idx:fieldType ?type) luc:config ("default") .
}
```

### Limits

- A SPARQL property path cannot read `luc:config` output. For example,
  `rdf:rest*/rdf:first` cannot walk a sequence `sh:path`. Use one `luc:config` call per
  list cell, or `CONSTRUCT` the configuration and query the result.
- Query errors: an index without `text:exposeConfig true`, an unknown selector, and a
  selector that is not a literal.
- Query build errors: a subject that is not three elements, and an object that is not one
  selector.

## luc:stats

### Syntax

```sparql
(?s ?p ?o) luc:stats (indexSelector)
```

### Purpose

Use `luc:stats` to get figures about the selected index's contents as triples: the
number of entities and documents, the index size, and for each field the number of
documents, distinct terms, tokens or points. It is always available; no setting controls
it.

### Arguments

| Position | Meaning |
|---|---|
| `indexSelector` | The index, as for `luc:query` |

### Subject elements

As for [`luc:config`](#lucconfig): each of `?s`, `?p` and `?o` is a variable or a constant,
and the call matches like one triple pattern.

### Returned triples

The subjects are the nodes `luc:config` uses, so the two join. Index figures have the
index resource as subject: the URI or blank node that declares the index in the
configuration file. Field figures have the field IRI as subject. Every value is an
`xsd:long`.

| Subject | Predicate | Value |
|---|---|---|
| index | `luc:entityCount` | Live entities |
| index | `luc:documentCount` | Live Lucene documents, including the child documents of `idx:nested` blocks |
| index | `luc:deletedDocumentCount` | Deleted documents not yet merged away |
| index | `luc:segmentCount` | Lucene segments |
| index | `luc:sizeInBytes` | Size of the main index's segment files. The taxonomy index is not included |
| `TextField`, `KeywordField` | `luc:documentCount` | Documents with at least one term in the field |
| `TextField`, `KeywordField` | `luc:termCount` | Distinct terms. For a keyword field, distinct values |
| `TextField`, `KeywordField` | `luc:tokenCount` | Terms indexed, counting repeats |
| `IntField`, `LongField`, `DoubleField`, `TemporalField`, `LatLonField` | `luc:documentCount` | Documents with at least one value in the field |
| the same | `luc:pointCount` | Points indexed. A `LatLonField` line or polygon is indexed as several triangles, and each triangle counts |

A field with no indexed values reports `0`. A field declared `idx:indexed false` also
reports `0`.

### Examples

Distinct values of each keyword field, joined with `luc:config`, which needs
[`text:exposeConfig true`](03-configuration.md#textexposeconfig):

```sparql
PREFIX luc: <urn:jena:lucene:index#>
PREFIX idx: <urn:jena:lucene:index#>

SELECT ?field ?values WHERE {
  (?field idx:fieldType idx:KeywordField) luc:config ("default") .
  (?field luc:termCount ?values) luc:stats ("default") .
}
```

### Limits

- Field figures include deleted documents that are not yet merged away. After updates and
  deletes, the figures can be higher than what a query finds. `luc:deletedDocumentCount`
  gives the number of such documents.
- A field inside an `idx:nested` block is held on child documents, so its
  `luc:documentCount` counts child records.
- The figures include every committed update.
- Query errors: an unknown selector, and a selector that is not a literal.
- Query build errors: a subject that is not three elements, and an object that is not one
  selector.

## CQL2-JSON Filters

The `property` entry is a field IRI or an `idx:fieldName` (see
[Naming a field](#naming-a-field)).

Exact match:

```json
{"op":"=","args":[{"property":"urn:jena:lucene:field#state"},"http://example.org/mining/state/WA"]}
```

Conjunction:

```json
{
  "op":"and",
  "args":[
    {"op":"=","args":[{"property":"urn:jena:lucene:field#commodity"},"http://example.org/mining/commodity/Gold"]},
    {"op":"=","args":[{"property":"urn:jena:lucene:field#state"},"http://example.org/mining/state/WA"]}
  ]
}
```

Spatial:

```json
{"op":"s_intersects","args":[{"property":"urn:jena:lucene:field#location"},{"bbox":[112,-44,154,-10]}]}
```

### `text_query` — analyzer-aware text matching

`=` compares exact terms and applies no analyzer. Use `text_query` for text matching
through an analyzer, such as edge-n-gram typeahead, a lowercased keyword, standard
tokenisation or stemming:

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
  [03-configuration.md → Choosing an Analyzer for a TEXT Field](03-configuration.md#choosing-an-analyzer-for-a-text-field).
- An edge-n-gram field matches words in the middle of a value only when it declares
  `text:tokenized true`.

Which operator to use:

| Operator | Use for |
|---|---|
| `=` | Exact equality on `KEYWORD`, numeric and temporal fields; root-level entity-type pivots |
| `text_query` | `TEXT` fields with an analyzer: typeahead, full-text search, edge-n-gram |
| `like` | Wildcard patterns (`%`, `_`) on `KEYWORD` and `TEXT` fields |

### Nested same-child filters

Use these for `idx:nested` child records, such as qualified identifiers or
`prov:qualifiedAttribution` records. Clauses on fields in the same nested scope, in the
same CQL subtree, match one child together. A parent matches only when one child
satisfies all of those clauses.

**Qualified identifier, two `KEYWORD` clauses** (`schema:identifier` with `propertyID` and
`value`):

```json
{
  "op": "and",
  "args": [
    {"op":"=","args":[{"property":"urn:jena:lucene:field#identifierType"},"company"]},
    {"op":"=","args":[{"property":"urn:jena:lucene:field#identifierValueExact"},"Bellbird"]}
  ]
}
```

This returns only entities with one identifier record that has `propertyID="company"` and
`value="Bellbird"`. An entity where one identifier has the type and another has the value
does not match.

**Qualified attribution, `KEYWORD` and `TEXT` clauses** (`prov:qualifiedAttribution` with
`hadRole` and `agent`):

```json
{
  "op": "and",
  "args": [
    {"op":"=","args":[{"property":"urn:jena:lucene:field#attributionRole"},"Principal Investigator"]},
    {"op":"text_query","args":[{"property":"urn:jena:lucene:field#attributionAgentText"},"Sarah Jones"]}
  ]
}
```

A report matches only when one attribution record has
`hadRole="Principal Investigator"` and an agent that matches `Sarah Jones` as a phrase.
For names, use a `TEXT` field without an n-gram twin. See
[03-configuration.md → Person names](03-configuration.md#person-names).

Clauses match one child together only within one CQL subtree. A clause in `queryString`
and a clause in `cqlFilter` are in different subtrees. For same-child matching, put both
clauses in `cqlFilter`.

### Naming a field

A filter can name a field by its IRI or by its `idx:fieldName`. Both forms work in
`luc:query` and `luc:facet`.

A name that resolves to no field raises `TextIndexException`. A filter on a field that
exists but is not indexed also raises it.

In `luc:facet`, a facet spec that matches no field and no hierarchy dimension raises an
error.

### Clauses that raise an error

Every clause of a filter is applied, or the query is refused with a message that names
the clause. Inside an `or`, one clause that cannot be applied refuses the whole query.
These clauses raise an error:

| Clause | Reason |
|---|---|
| `text_query` or `like` on a numeric, temporal or spatial field | No defined meaning |
| A range operator on a `KEYWORD` field | No order to compare against |
| An operator other than `=` and `<>` on `entityIri` | Only `=` and `<>` are defined for `entityIri` |
| A property that names no field, or a field that is not indexed | Nothing to filter on |

## Graph Scoping

This section describes the target model. It is not implemented. Design:
[graph filtering target model](2026-04-08-graph-filtering-target-model.md) and
[source graph indexing](2026-07-31_source_graph_indexing_design.md).

- Graph scoping is a document-level CQL filter. `luc:query` has no `?graph` result
  element, and the property function signatures do not change.
- The filter target is a reserved synthetic field IRI,
  `urn:jena:lucene:field#sourceGraph`.
- The field is a multi-valued `KEYWORD` field that holds every graph read while indexing
  the entity's document. Graph provenance applies to the whole document. It is not
  recorded per match.
- An index-time option may restrict indexing to a configured set of graphs. With that
  option, `sourceGraph` holds only the indexed graphs. This option is deferred.

```json
{"op":"=","args":[{"property":"urn:jena:lucene:field#sourceGraph"},"http://example.org/graph/A"]}
```

## Sort Specs

A sort field is a field IRI. A Lucene field name is not accepted.

```json
[
  {"field":"urn:jena:lucene:field#year","order":"desc"},
  {"field":"urn:jena:lucene:field#title"}
]
```

A single sort object without the array is also accepted.

| Key | Values | Default |
|---|---|---|
| `field` | Field IRI, or the [entity IRI key](#entity-iri) | Required |
| `order` | `"asc"` or `"desc"` | `"asc"` |
| `missing` | `"first"` or `"last"`: where entities with no value for the field go | Lucene's placement for a flat sort; `"last"` with a `selector` |
| `selector` | See [Nested Sort Selector](#nested-sort-selector) | None |

Any other key is an error. The message lists the expected keys. A sort spec that uses the
key `filter` gets a message that names `selector`.

### Sort errors

A sort that the index cannot carry out is a query error:

- an unknown field IRI, including a misspelled [entity IRI key](#entity-iri)
- a field without sort doc values. A `KEYWORD` field needs `idx:sortable`. A numeric or
  temporal field needs `idx:sortable` or `idx:facetable`.
- a `TEXT` or `LatLon` field
- a field that occurs only inside `idx:nested` blocks, without a
  [selector](#nested-sort-selector)

### Entity IRI

The reserved key `urn:jena:lucene:index#entity` sorts by entity IRI:

```json
[
  {"field":"urn:jena:lucene:field#title","order":"asc","missing":"last"},
  {"field":"urn:jena:lucene:index#entity","order":"asc"}
]
```

As the last key, it gives hits that tie on all other keys an order that does not change
when an entity is updated or re-inserted. It also works as any other key: with `"desc"`,
alone, or first.

- IRIs compare by code point, which is the byte order of their UTF-8 form. Jena's
  `ORDER BY STR(?entity)` also compares by code point, so the key and `ORDER BY` give the
  same order.
- `missing` has no effect, because every entity has an IRI.
- A `selector` is an error.
- On an index that holds documents written before the key existed, a sort by the key or
  cursor paging raises `[LUC_ENTITY_SORT_NEEDS_REBUILD]`. Rebuild the index to fix it.
- The key adds cost to a deep `offset` when many hits tie on the earlier keys.

### Nested Sort Selector

To sort by a value from one specific nested child record, add a `selector` to the sort
object. For example, to sort by the identifier value where `identifierType` is
`companyID`:

```json
{
  "field":    "urn:jena:lucene:field#identifierValue",
  "selector": {"field":"urn:jena:lucene:field#identifierType","eq":"companyID"},
  "order":    "asc",
  "missing":  "last"
}
```

| Key | Meaning |
|-----|---------|
| `field` | The child field to sort on. Must be `idx:sortable`. The nested scope comes from this field |
| `selector.field` | The discriminator field on the same child document |
| `selector.eq` | The value the discriminator must equal: a string, number or boolean |
| `order` | `asc` (default) or `desc`, as for a flat sort |
| `missing` | `first` or `last`: where entities with no matching child go. Default `last` |

- The `selector` chooses which child supplies the sort key. It removes no entities. An
  entity with no matching child stays in the results and is placed by `missing`.
- To restrict which entities appear, add a clause to `cqlFilter`. A `cqlFilter` clause
  does not change the sort key. A filter clause and a selector can be used together.
- When an entity has several matching children, the key is the minimum (ascending) or the
  maximum (descending).
- Without a `selector`, a sort on a field that also occurs on the parent uses all the
  entity's values: an entity with companyID `C-200` and govID `A-000` sorts on `A-000`.
- Both fields must be in the same `idx:nested` block.
- A `selector` on a field that is not nested is an error:
  `Sort selector requires a nested field`.

Configuration for the example above:

```turtle
:sampleShape idx:nested [
    idx:joinPath sdo:identifier ;
    # discriminator -> sort selector
    idx:property [ idx:field field:identifierType  ; sh:path sdo:propertyID ] ;
    # value         -> sort key
    idx:property [ idx:field field:identifierValue ; sh:path sdo:value ] ;
] .

field:identifierType
    idx:fieldName "identifierType" ; idx:fieldType idx:KeywordField ;
    idx:indexed true ; idx:facetable true .

field:identifierValue
    idx:fieldName "identifierValue" ; idx:fieldType idx:KeywordField ;
    idx:sortable true .
```

## Shared Execution

`luc:query`, `luc:facet`, `luc:match`, `luc:nestedMatch` and `luc:fields` share one Lucene
search when these match:

- resolved index
- search field spec
- query string
- CQL filter
- sort spec

`luc:facet` applies its own parameters, such as facet fields, `maxValues` and `minCount`,
after the shared search.

- A `luc:query` that pages by cursor runs its own search. `luc:facet` does not share it.
- `luc:match`, `luc:nestedMatch` and `luc:fields` find their search through `?hit`. In a
  query with two `luc:query` patterns over different searches, each `?hit` joins to the
  right search.
- Entity IRIs, match details, child records and field values are read only when the query
  asks for them. They are read against the index state that the search used. The search
  holds that state until `luc:query`'s results are consumed or the query is closed or
  cancelled.

The query fails with an error that asks for it to be run again when both of these are
true:

- A read happens after the search released its index state, or a later `luc:query` over
  the same search needs more hits than were fetched.
- The index was committed after the search.
