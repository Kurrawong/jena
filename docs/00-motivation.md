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

- One SPARQL query gives a search page, its total and the sideways counts for every
  selected facet: `luc:query` and `luc:facet` in one query share one Lucene search.
- One stored query serves every form shape: the search form is passed as a text query
  and a CQL2-JSON filter.

## Limits

- Paths are fixed at index time; changing one needs a rebuild.
- Update throughput at scale is not yet measured.

## Further reading

- [01-user-guide.md](01-user-guide.md): build and query an index.
- [02-sparql-api.md](02-sparql-api.md): `luc:` functions and CQL2-JSON filters.
- [03-configuration.md](03-configuration.md): configuration terms.
- [06-design-decisions.md](06-design-decisions.md): reasons for the design.
