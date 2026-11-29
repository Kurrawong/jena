# Why an entity-per-document index

This page explains what the SHACL-mode index in `jena-text` does, the problems it is
designed for, and what it costs. The configuration terms are in
[03-configuration.md](03-configuration.md) and the query functions are in
[02-sparql-api.md](02-sparql-api.md).

## The problem

A search page over RDF data usually asks for several things at once: words in a label,
a few property values, a place on a map, a sort order, one page of results, the total
number of hits, and counts of each value for the filters beside the results.

In SPARQL, each of these conditions is a graph pattern. A search for features named
"creek" in Western Australia, inside a bounding box, with counts by type, joins the
text matches to the state of each match, to its geometry and to its type, then groups
and counts. A total, a sort or a count covers the whole result set, so the engine must
join every candidate along every path before it can return the first page. The work
grows with the number of candidates: a word that matches 100,000 resources gives
100,000 rows to each join, even when the page shows ten.

The classic `jena-text` index, configured with `text:entityMap`, indexes one Lucene
document per triple. `text:query` returns the subjects whose literal matches the text.
Every other condition, and every count, is still a SPARQL join over those subjects.

## What the index does

### One document per resource, gathered along SHACL paths

Each resource that matches a shape's `sh:targetClass` becomes one Lucene document. Each
`sh:property` in the shape names a field and a SHACL property path. At index time the
indexer follows the path from the resource and writes every value it reaches into the
field.

```turtle
:FeatureShape
    sh:targetClass ex:Feature ;
    sh:property [ idx:field field:label ; sh:path rdfs:label ] ;
    sh:property [ idx:field field:state ; sh:path ( ex:inRegion skos:broader ) ] ;
    sh:property [ idx:field field:location ; sh:path ( geo:hasDefaultGeometry geo:asWKT ) ] .
```

The joins from a feature to its state and to its geometry happen once, when the
document is built. At query time, the state and the geometry are fields on the same
document as the label, so one Lucene query tests all three.

A path can be a predicate, a sequence, an inverse step or a set of alternatives, and
the forms combine. A `sh:node` step can select only the nodes that conform to a node
shape. Repeat paths such as `sh:zeroOrMorePath` are refused when the configuration loads,
because the change listener cannot follow them back to the resource.

### Fields are separate from shapes

A field is declared once, with its type and flags. Several shapes can feed the same
field, each with its own path. A `field:state` filter or facet then covers every class
that feeds it, whatever path each class uses to reach a state:

```turtle
:BoreholeShape
    sh:targetClass ex:Borehole ;
    sh:property [ idx:field field:state ; sh:path ( ex:site ex:inRegion skos:broader ) ] .
```

One index can hold several classes. A query names fields, and the paths stay in the
configuration.

### Typed fields

Each field has a type, and each type is written as the Lucene field that suits it.

| `idx:fieldType` | Lucene representation | Supports |
|---|---|---|
| `idx:TextField` | analysed terms | full-text search with a configurable analyzer |
| `idx:KeywordField` | exact terms | equality and `in`; facets and sort through doc values |
| `idx:IntField`, `idx:LongField`, `idx:DoubleField` | `IntPoint`, `LongPoint`, `DoublePoint` | range filters, range facets, numeric sort |
| `idx:TemporalField` | points over the instant's epoch value | date and time ranges and sort |
| `idx:LatLonField` | `LatLonShape` | `s_intersects`, `s_within`, `s_contains`, `s_disjoint` |

`idx:facetable` and `idx:sortable` add the doc values that facets and sorts read. The
classic index has text fields only.

### Filters in CQL2-JSON

`luc:query` and `luc:facet` take filters as [CQL2-JSON](https://docs.ogc.org/is/21-065r2/21-065r2.html),
the filter language of OGC API – Features Part 3. A client builds a JSON object and passes it as one
argument, so it writes no SPARQL:

```json
{"op":"and","args":[
  {"op":"=","args":[{"property":"urn:jena:lucene:field#state"},"http://example.org/state/WA"]},
  {"op":"s_intersects","args":[{"property":"urn:jena:lucene:field#location"},{"bbox":[112,-35,129,-13]}]}
]}
```

The index compiles the filter to one Lucene query. Because the query text never
changes, a query that takes the filter as a `VALUES` parameter can be stored and reused
unchanged. A client that already writes CQL2 filters for an OGC API – Features service
can send the same filters here.

### Hits, total, sort, page and counts from one search

When `luc:query` and `luc:facet` appear in the same SPARQL query with the same text and
filter, they share one Lucene search. That search returns the page of hits, the total
number of hits and the facet counts. A sort spec is applied by Lucene on doc values, so
Jena receives only the page of hits that Lucene selected. A cursor (`after`) starts a
page where the previous one ended. In a measurement over 60,000 sorted hits, a page after
a cursor took 1–5 ms at any depth, and the same page by `offset` took 11–35 ms.

### Facets

`luc:facet` counts values with Lucene's facet module:

- value counts for keyword fields;
- counts per numeric range;
- hierarchical facets (`idx:facetHierarchy`), counted level by level as a user drills
  down, for example state, then region, then area;
- sideways counts, the default: each selected facet is counted without its own
  selection, so a filter panel still shows the other values a user can switch to. This
  uses Lucene `DrillSideways`.

Sideways counts need the facet values and the text on the same document. The classic
triple-per-document index cannot provide them.

### Nested records

RDF often describes a qualified relation as a node of its own: an observation with a
value, a unit and a date, or an attribution with an agent and a role. Indexed as flat
fields, "role is Principal Investigator and agent is Dr Sarah Jones" matches a resource
where one person holds the role and a different person is named.

`idx:nested` indexes each such node as a child document of its resource, with Lucene
block join (`ToParentBlockJoinQuery`). The conditions in one nested clause must then
hold on the same child. `luc:nestedMatch` returns the child records that matched.

### The index follows updates

A SPARQL Update that changes a value on any indexed path rebuilds the documents of the
affected resources in the same write. The change listener reverses each path to find
them, so a change two steps from the resource reaches it.

### The configuration is data

The configuration is SHACL, and the index reads it with jena-shacl's vocabulary and path
parser. `luc:config` returns the configuration of a running index as triples through the
query endpoint, so tools can read and edit an index definition with SPARQL.

The classic `text:query` index is unchanged and can run beside a SHACL-mode index.

## Comparison with the classic index

| | Classic (`text:entityMap`) | SHACL mode (`text:shapes`) |
|---|---|---|
| Lucene document | one per triple | one per resource |
| Values from other nodes | joined in SPARQL at query time | gathered along SHACL paths at index time |
| Field types | text | text, keyword, int, long, double, temporal, geometry |
| Filters | SPARQL patterns and `FILTER` | CQL2-JSON, run in Lucene |
| Sort and page | SPARQL `ORDER BY`, `LIMIT` over all matches | in Lucene, by score, field or cursor |
| Facet counts | SPARQL `GROUP BY` over all matches | Lucene facets, including sideways and hierarchical |
| Conditions on one qualified node | SPARQL patterns | nested documents with block join |

## Measurements

The figures below come from the ASGS knowledge graph in
[asgs-rdf](https://github.com/recalcitrantsupplant/asgs-rdf), measured on 2026-11-26 and
2026-11-27 with the image `ghcr.io/kurrawong/fuseki-lucene-shacl:sha-ff15690`. The
repository's `pattern/bench` directory has the method and every result.

With 49.5 million quads and 457,401 documents in one index, on one 4-CPU machine, a
search with facets through Caddy, sqlib and Fuseki took 21.6 ms at the median and
141.5 ms at the 95th percentile over five repetitions.

The same feature queries were also run against [QLever](https://github.com/ad-freiburg/qlever),
a SPARQL engine, on 16.8 million quads, with 6 CPUs each.
Both engines returned the same answers for all 166 cases. Selected warm times, median and
95th percentile in milliseconds:

| Task | Fuseki with this index | QLever |
|---|---|---|
| Feature search page | 10.2 / 64.8 | 68.7 / 7,024.8 |
| Feature facets | 18.9 / 84.8 | 124.0 / 6,860.2 |
| Map features in a box | 52.1 / 596.1 | 97.1 / 3,680.7 |
| Facets with no filter | 61.7 / 62.7 | 9.6 / 19.3 |
| Feature detail | 5.1 / 6.3 | 52.3 / 58.4 |

QLever was faster for facet counts with no text or filter. Fuseki with the index was
faster for the tasks that combine text, filters and counts. QLever built its
index in 128 s against 453 s and used 1.01 GB on disk against 5.86 GB.

## Costs and limits

- Paths are evaluated at index time. Changing a path or a field type needs a rebuild of
  the index.
- A query can filter, sort and count only on fields the configuration declares. Other
  conditions are SPARQL patterns joined to the hits.
- Each change rebuilds the whole document of each affected resource. Update throughput
  has not been measured at scale; see
  [07-future-work.md](07-future-work.md#update-performance-at-scale).
- The index stores a copy of the values it gathers, so it needs disk beyond the TDB2
  database: 986 MB for the 457,401 ASGS documents above.

The reasons behind individual choices are in [06-design-decisions.md](06-design-decisions.md).
