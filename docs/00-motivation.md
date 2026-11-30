# Overview

The SHACL-mode index in `jena-text` builds one Lucene document per resource and answers
text search, filters, sort, paging and facet counts in one Lucene search.

## Problem statement

- Search applications combine text, property filters, spatial filters, sort, paging and
  facet counts in one request.
- In SPARQL, each condition is a join. Totals, sorts and counts need every match joined
  first, so cost grows with the number of matches.
- The classic `jena-text` index (`text:entityMap`) stores one document per triple. It
  finds subjects by text; every other condition and every count is still a SPARQL join.

## Approach

1. **One document per resource.** SHACL property paths in the configuration say where
   each field's values come from. The joins run once, at index time.
2. **Fields are separate from shapes.** Several classes can feed one field by different
   paths, so one filter or facet covers them all.
3. **Typed fields.** Text, keyword, numeric, temporal and geometry fields, with Lucene
   range, spatial, sort and facet support.
4. **Lucene facets.** Value, range and hierarchical counts, and sideways counts for
   filter panels.
5. **Nested records.** Qualified relations are indexed as child documents, so all
   conditions in a clause match the same record.
6. **CQL2-JSON filters.** The filter language of OGC API – Features. Clients pass JSON;
   the SPARQL query stays fixed and can be stored and parameterised.
7. **Kept current.** A SPARQL Update rebuilds the affected documents in the same write.

The classic `text:query` index is unchanged.

## Results

Fuseki with this index against QLever on 16.8 million quads of the ASGS knowledge graph,
6 CPUs each. Each engine used the features it offers for search: Fuseki the Lucene index
with CQL2-JSON filters; QLever its text index, materialized views and GeoSPARQL. Both
returned the same answers for all 166 feature cases.

Warm response times in ms, median / 95th percentile, and SPARQL queries per request:

| Task | Fuseki | QLever | Queries, Fuseki | Queries, QLever |
|---|---|---|---|---|
| Search page with total | 10.2 / 64.8 | 68.7 / 7,020 | 1 | 2 |
| Facet counts | 18.9 / 84.8 | 124 / 6,860 | 1 | 1 + one per selected facet |
| Facet counts, no text or filter | 61.7 / 62.7 | 9.6 / 19.3 | 1 | 1 |
| Map features in a box | 52.1 / 596 | 97.1 / 3,680 | 1 | 1 |
| Feature detail | 5.1 / 6.3 | 52.3 / 58.4 | 1 | 1 |
| Document search with total | 5.6 / 7.5 | 20.6 / 25.5 | 1 | 2 |
| Search page with total and facets, *s* facets selected | | | 1 | 3 + *s* |

The last row is a whole search page after a user has selected facet values. In Fuseki,
`luc:query` and `luc:facet` go in one SPARQL query and share one Lucene search, which
gives the page, the total and the sideways counts for every selected facet. QLever needs
one query per selected facet.

Fuseki runs one stored query per task, with the search form passed as a text query and a
CQL2-JSON filter. QLever needs a separate stored query for each form shape (number of
words, facet clauses, area range, map box), because its text search takes each word as a
constant and it has no filter argument.

At 49.5 million quads (457,401 documents, 4 CPUs), search with facets took 21.6 / 142 ms.

Method and full results: [asgs-rdf](https://github.com/recalcitrantsupplant/asgs-rdf).

## Limits

- Paths are fixed at index time; changing one needs a rebuild.
- Update throughput at scale is not yet measured.

## Further reading

- [01-user-guide.md](01-user-guide.md): build and query an index.
- [02-sparql-api.md](02-sparql-api.md): `luc:` functions and CQL2-JSON filters.
- [03-configuration.md](03-configuration.md): configuration terms.
- [06-design-decisions.md](06-design-decisions.md): reasons for the design.
