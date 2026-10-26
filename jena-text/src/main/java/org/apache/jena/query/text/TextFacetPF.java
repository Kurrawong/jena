/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 *
 *   SPDX-License-Identifier: Apache-2.0
 */

package org.apache.jena.query.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.jena.atlas.json.JsonArray;
import org.apache.jena.atlas.json.JsonObject;
import org.apache.jena.atlas.json.JsonValue;
import org.apache.jena.atlas.logging.Log;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.QueryBuildException;
import org.apache.jena.query.QueryExecException;
import org.apache.jena.query.text.cql.CqlExpression;
import org.apache.jena.query.text.cql.CqlFilterException;
import org.apache.jena.query.text.cql.CqlParser;
import org.apache.jena.sparql.core.Substitute;
import org.apache.jena.sparql.core.Var;
import org.apache.jena.sparql.engine.ExecutionContext;
import org.apache.jena.sparql.engine.QueryIterator;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sparql.engine.binding.BindingBuilder;
import org.apache.jena.sparql.engine.iterator.QueryIterPlainWrapper;
import org.apache.jena.sparql.pfunction.PropFuncArg;
import org.apache.jena.sparql.pfunction.PropertyFunctionBase;
import org.apache.jena.sparql.util.IterLib;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * SPARQL property function for facet counts ({@code luc:facet}).
 * <p>
 * <b>Syntax:</b>
 * <pre>
 * (?field ?value ?low ?high ?count) luc:facet (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount)
 * (?field ?value ?low ?high ?count) luc:facet (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount countMode)
 * </pre>
 * <p>
 * The second string literal is the field specification for text query scoping
 * (same as luc:query). CQL filters are JSON objects with an {@code "op"} key.
 * <p>
 * {@code countMode} is {@code "sideways"}, the default, or {@code "drilldown"}. Sideways
 * counts each field the filter selects on with its own selection left out; drill-down
 * counts every field under the full filter. Omitting the argument, or {@code ""}, is
 * {@code "sideways"}.
 */
public class TextFacetPF extends PropertyFunctionBase {
    private static final Logger log = LoggerFactory.getLogger(TextFacetPF.class);
    private static final int FACET_ARG_ARITY = 7;
    /** With the optional eighth argument, {@code countMode}. */
    private static final int FACET_ARG_ARITY_WITH_MODE = 8;
    private static final String MODE_SIDEWAYS = "sideways";
    private static final String MODE_DRILLDOWN = "drilldown";
    private static final String ARGS =
        "(indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount [countMode])";

    private ShaclTextIndexLucene textIndex = null;
    private boolean warningIssued = false;

    public TextFacetPF() {}

    @Override
    public void build(PropFuncArg argSubject, Node predicate, PropFuncArg argObject, ExecutionContext execCxt) {
        super.build(argSubject, predicate, argObject, execCxt);

        if (argSubject.isList()) {
            int size = argSubject.getArgListSize();
            if (size != 5) {
                throw new QueryBuildException("Subject must have exactly 5 variables: (field value low high count)");
            }
        } else {
            throw new QueryBuildException("Subject must be a 5-element variable list: (field value low high count)");
        }

        if (!argObject.isList()) {
            throw new QueryBuildException("luc:facet expects " + FACET_ARG_ARITY + " or "
                + FACET_ARG_ARITY_WITH_MODE + " object arguments: " + ARGS);
        }
        int size = argObject.getArgListSize();
        if (size != FACET_ARG_ARITY && size != FACET_ARG_ARITY_WITH_MODE) {
            throw new QueryBuildException("luc:facet expects " + FACET_ARG_ARITY + " or "
                + FACET_ARG_ARITY_WITH_MODE + " object arguments " + ARGS + ", got " + size);
        }
    }

    /** A filter that cannot be run is a bad request, which Fuseki answers with a 400. */
    @Override
    public QueryIterator exec(Binding binding,
                              PropFuncArg argSubject, Node predicate, PropFuncArg argObject,
                              ExecutionContext execCxt) {
        try {
            return execute(binding, argSubject, predicate, argObject, execCxt);
        } catch (CqlFilterException ex) {
            throw ex.asParseError();
        }
    }

    private QueryIterator execute(Binding binding,
                                  PropFuncArg argSubject, Node predicate, PropFuncArg argObject,
                                  ExecutionContext execCxt) {

        argSubject = Substitute.substitute(argSubject, binding);
        argObject = Substitute.substitute(argObject, binding);

        // Parse subject variables: (?field ?value ?low ?high ?count)
        SubjectVars subjectVars = parseSubjectVars(argSubject);

        // Parse object arguments
        FacetArgs args = parseObjectArgs(argObject);
        if (args == null || args.facetRequest.isEmpty()) {
            return IterLib.noResults(execCxt);
        }

        ShaclIndexSelection.Resolved resolvedTextIndex = ShaclIndexSelection.resolve(execCxt, execCxt.getDataset(), args.indexSelector);
        if (resolvedTextIndex == null) {
            if (!warningIssued) {
                Log.warn(getClass(), "No text index - no facet counts available");
                warningIssued = true;
            }
            return IterLib.noResults(execCxt);
        }
        textIndex = resolvedTextIndex.index();

        if (!textIndex.isFacetingEnabled()) {
            Log.warn(getClass(), "Faceting is not enabled on this text index. Configure facet fields in the index definition.");
            return IterLib.noResults(execCxt);
        }

        FacetArgs validatedArgs = validateFacetArgs(args);

        // Get facet counts via SearchExecution for shared state
        Map<String, List<FacetValue>> facetCounts;
        try {
            log.debug("TextFacetPF: searchFields={} cqlFilter={} queryString='{}' facetFields={}",
                validatedArgs.searchFields, validatedArgs.cqlFilter, validatedArgs.queryString, validatedArgs.facetRequest);

            SearchExecution se = SearchExecution.getOrCreate(
                execCxt, resolvedTextIndex.identity(), validatedArgs.searchFields, validatedArgs.queryString,
                validatedArgs.cqlFilter, null, textIndex, null, null);
            facetCounts = se.getFacetCounts(validatedArgs.facetRequest, validatedArgs.maxValues, validatedArgs.minCount);
        } catch (CqlFilterException e) {
            // Not applying a filter would count more than was asked for.
            throw e;
        } catch (Exception e) {
            log.error("Error getting facet counts: {}", e.getMessage());
            return IterLib.noResults(execCxt);
        }

        return generateBindings(binding, subjectVars, facetCounts, execCxt);
    }

    private QueryIterator generateBindings(Binding binding, SubjectVars subjectVars,
            Map<String, List<FacetValue>> facetCounts, ExecutionContext execCxt) {

        Var fieldVar = Var.isVar(subjectVars.fieldNode) ? Var.alloc(subjectVars.fieldNode) : null;
        Var valueVar = subjectVars.valueNode != null ? Var.alloc(subjectVars.valueNode) : null;
        Var lowVar = subjectVars.lowNode != null ? Var.alloc(subjectVars.lowNode) : null;
        Var highVar = subjectVars.highNode != null ? Var.alloc(subjectVars.highNode) : null;
        Var countVar = subjectVars.countNode != null ? Var.alloc(subjectVars.countNode) : null;

        ShaclIndexMapping mapping = textIndex.getShaclMapping();
        List<Binding> bindings = new ArrayList<>();

        for (Map.Entry<String, List<FacetValue>> entry : facetCounts.entrySet()) {
            String field = entry.getKey();
            ShaclIndexMapping.FieldDef fd = mapping.findFieldByName(field);
            for (FacetValue fv : entry.getValue()) {
                BindingBuilder builder = Binding.builder(binding);
                if (fieldVar != null) {
                    builder.add(fieldVar, fd != null ? fd.getFieldIRI()
                        : NodeFactory.createLiteralString(field));
                }
                if (valueVar != null && fv.getKind() == FacetValue.Kind.VALUE) {
                    builder.add(valueVar, facetValueNode(fd, fv.getValue()));
                }
                if (lowVar != null && fv.getKind() == FacetValue.Kind.RANGE && fv.getLow() != null) {
                    builder.add(lowVar, facetValueNode(fd, fv.getLow()));
                }
                if (highVar != null && fv.getKind() == FacetValue.Kind.RANGE && fv.getHigh() != null) {
                    builder.add(highVar, facetValueNode(fd, fv.getHigh()));
                }
                if (countVar != null) {
                    builder.add(countVar, NodeFactory.createLiteralDT(
                        String.valueOf(fv.getCount()), XSDDatatype.XSDlong));
                }
                bindings.add(builder.build());
            }
        }

        return QueryIterPlainWrapper.create(bindings.iterator(), execCxt);
    }

    private static Node facetValueNode(ShaclIndexMapping.FieldDef fd, String value) {
        if (fd == null) return NodeFactory.createLiteralString(value);
        return switch (fd.getFieldType()) {
            case KEYWORD -> looksLikeUri(value)
                ? NodeFactory.createURI(value)
                : NodeFactory.createLiteralString(value);
            case TEXT    -> NodeFactory.createLiteralString(value);
            case INT     -> NodeFactory.createLiteralDT(value, XSDDatatype.XSDinteger);
            case LONG    -> NodeFactory.createLiteralDT(value, XSDDatatype.XSDlong);
            case DOUBLE  -> NodeFactory.createLiteralDT(value, XSDDatatype.XSDdouble);
            case TEMPORAL -> NodeFactory.createLiteralDT(value,
                value.contains("T") ? XSDDatatype.XSDdateTime : XSDDatatype.XSDdate);
            case LATLON, PERIOD -> NodeFactory.createLiteralString(value);
        };
    }

    private static boolean looksLikeUri(String value) {
        return value.contains("://") || value.startsWith("urn:");
    }

    /**
     * Parse the object argument list.
     * <p>
     * Arg order: (indexSelector fieldSpec queryString facetFields cqlFilter maxValues minCount)
     */
    private FacetArgs parseObjectArgs(PropFuncArg argObject) {
        if (!argObject.isList()) {
            throw new QueryExecException("luc:facet expects " + FACET_ARG_ARITY + " or "
                + FACET_ARG_ARITY_WITH_MODE + " object arguments " + ARGS);
        }
        List<Node> list = argObject.getArgList();
        if (list.size() != FACET_ARG_ARITY && list.size() != FACET_ARG_ARITY_WITH_MODE) {
            throw new QueryExecException("luc:facet expects " + FACET_ARG_ARITY + " or "
                + FACET_ARG_ARITY_WITH_MODE + " object arguments " + ARGS + ", got " + list.size());
        }

        String indexSelector = requireLiteralString(list.get(0), "indexSelector");
        List<String> searchFields = new ArrayList<>();
        List<String> facetFields = new ArrayList<>();
        List<FacetRequest.RangeFacetSpec> rangeFields = new ArrayList<>();
        parseFieldSpec(requireLiteralString(list.get(1), "fieldSpec"), searchFields);
        String queryString = requireLiteralString(list.get(2), "queryString");
        parseFacetRequestArray(requireLiteralString(list.get(3), "facetFields"), facetFields, rangeFields);
        CqlExpression cqlFilter = parseCqlFilter(requireLiteralString(list.get(4), "cqlFilter"));
        int maxValues = parseInteger(list.get(5), "maxValues");
        int minCount = parseInteger(list.get(6), "minCount");
        boolean sideways = list.size() < FACET_ARG_ARITY_WITH_MODE
            || parseCountMode(requireLiteralString(list.get(7), "countMode"));

        return new FacetArgs(indexSelector, searchFields, queryString,
            new FacetRequest(facetFields, rangeFields, sideways), cqlFilter, maxValues, minCount);
    }

    private static String requireLiteralString(Node node, String label) {
        if (!node.isLiteral()) {
            throw new QueryExecException("luc:facet " + label + " must be a literal, got: " + node);
        }
        return node.getLiteralLexicalForm();
    }

    private static void parseFieldSpec(String fieldSpec, List<String> searchFields) {
        if ("default".equals(fieldSpec)) {
            searchFields.add("default");
            return;
        }
        if (!fieldSpec.startsWith("[")) {
            throw new QueryExecException("luc:facet fieldSpec must be \"default\" or a JSON array of field IRIs");
        }
        JsonArray arr = StrictJson.parseAny(fieldSpec).getAsArray();
        for (int i = 0; i < arr.size(); i++) {
            searchFields.add(arr.get(i).getAsString().value());
        }
    }

    private static CqlExpression parseCqlFilter(String filterLex) {
        if (filterLex.isEmpty()) {
            return null;
        }
        return CqlParser.parse(filterLex);
    }

    private static int parseInteger(Node node, String label) {
        try {
            return Integer.parseInt(requireLiteralString(node, label));
        } catch (NumberFormatException ex) {
            throw new QueryExecException("luc:facet " + label + " must be an integer literal, got: " + node);
        }
    }

    /** Whether {@code countMode} asks for sideways counts. */
    private static boolean parseCountMode(String mode) {
        return switch (mode) {
            case "", MODE_SIDEWAYS -> true;
            case MODE_DRILLDOWN -> false;
            default -> throw new QueryExecException("luc:facet countMode must be \"" + MODE_SIDEWAYS
                + "\" or \"" + MODE_DRILLDOWN + "\", got \"" + mode + "\"");
        };
    }

    private void parseFacetRequestArray(String json, List<String> facetFields, List<FacetRequest.RangeFacetSpec> rangeFields) {
        JsonValue value = StrictJson.parseAny(json);
        if (!value.isArray()) {
            throw new QueryExecException("luc:facet facetFields must be a JSON array");
        }
        JsonArray arr = value.getAsArray();
        for (int i = 0; i < arr.size(); i++) {
            JsonValue item = arr.get(i);
            if (item.isString()) {
                facetFields.add(item.getAsString().value());
                continue;
            }
            if (!item.isObject()) {
                throw new QueryExecException("Facet request entries must be strings or range objects");
            }
            JsonObject obj = item.getAsObject();
            if (!obj.hasKey("field") || !obj.hasKey("ranges")) {
                throw new QueryExecException("Range facet objects must contain 'field' and 'ranges'");
            }
            String field = obj.get("field").getAsString().value();
            JsonArray ranges = obj.get("ranges").getAsArray();
            List<String> boundaries = new ArrayList<>(ranges.size());
            for (int j = 0; j < ranges.size(); j++) {
                JsonValue rangeValue = ranges.get(j);
                if (rangeValue.isNull()) {
                    boundaries.add(null);
                } else if (rangeValue.isNumber()) {
                    boundaries.add(rangeValue.getAsNumber().value().toString());
                } else if (rangeValue.isString()) {
                    boundaries.add(rangeValue.getAsString().value());
                } else {
                    throw new QueryExecException("Range boundaries must be numeric, string, or null");
                }
            }
            rangeFields.add(new FacetRequest.RangeFacetSpec(field, boundaries));
        }
    }

    private FacetArgs validateFacetArgs(FacetArgs args) {
        FacetRequest request = args.facetRequest;
        List<String> validatedFlatFields = new ArrayList<>();
        for (String field : request.getFlatFields()) {
            if ("*".equals(field)) {
                validatedFlatFields.add(field);
                continue;
            }
            ShaclIndexMapping.FieldDef fd = textIndex.getShaclMapping().findField(field);
            if (fd != null && isNumericField(fd)) {
                throw new QueryExecException("Numeric facet field <" + field + "> requires a range object");
            }
            validatedFlatFields.add(field);
        }

        List<FacetRequest.RangeFacetSpec> validatedRanges = new ArrayList<>();
        for (FacetRequest.RangeFacetSpec spec : request.getRangeFields()) {
            ShaclIndexMapping.FieldDef fd = textIndex.getShaclMapping().findField(spec.fieldIri());
            if (fd == null) {
                throw new QueryExecException("Unknown range facet field <" + spec.fieldIri() + ">");
            }
            if (!isNumericField(fd)) {
                throw new QueryExecException("Range object field <" + spec.fieldIri() + "> is not numeric; use a string facet target instead");
            }
            if (!fd.isFacetable()) {
                throw new QueryExecException("Range facet field <" + spec.fieldIri() + "> is not facetable");
            }
            validateBoundaries(fd, spec);
            validatedRanges.add(spec);
        }

        return new FacetArgs(args.indexSelector, args.searchFields, args.queryString,
            new FacetRequest(validatedFlatFields, validatedRanges, request.isSideways()),
            args.cqlFilter, args.maxValues, args.minCount);
    }

    private void validateBoundaries(ShaclIndexMapping.FieldDef fd, FacetRequest.RangeFacetSpec spec) {
        List<String> boundaries = spec.boundaries();
        if (boundaries.size() < 2) {
            throw new QueryExecException("Range facet field <" + spec.fieldIri() + "> must have at least two boundaries");
        }
        for (int i = 0; i < boundaries.size(); i++) {
            String boundary = boundaries.get(i);
            if (boundary == null && i != 0 && i != boundaries.size() - 1) {
                throw new QueryExecException("Null range boundaries are allowed only at the start or end");
            }
            if (boundary == null) {
                continue;
            }
            switch (fd.getFieldType()) {
                case INT -> Integer.parseInt(boundary);
                case LONG -> Long.parseLong(boundary);
                case DOUBLE -> {
                    double v = Double.parseDouble(boundary);
                    if (Double.isNaN(v) || Double.isInfinite(v)) {
                        throw new QueryExecException("DOUBLE range boundaries must be finite");
                    }
                }
                case TEMPORAL -> LiteralFieldSupport.toEpochMillis(fd.getFieldType(), boundary);
                default -> throw new QueryExecException("Range object field <" + spec.fieldIri() + "> is not numeric; use a string facet target instead");
            }
            if (i > 0 && boundaries.get(i - 1) != null) {
                if (compareNumericLexical(fd, boundaries.get(i - 1), boundary) >= 0) {
                    throw new QueryExecException("Range boundaries for <" + spec.fieldIri() + "> must be strictly increasing");
                }
            }
        }
    }

    private int compareNumericLexical(ShaclIndexMapping.FieldDef fd, String left, String right) {
        return switch (fd.getFieldType()) {
            case INT -> Integer.compare(Integer.parseInt(left), Integer.parseInt(right));
            case LONG -> Long.compare(Long.parseLong(left), Long.parseLong(right));
            case DOUBLE -> Double.compare(Double.parseDouble(left), Double.parseDouble(right));
            case TEMPORAL -> Long.compare(
                LiteralFieldSupport.toEpochMillis(fd.getFieldType(), left),
                LiteralFieldSupport.toEpochMillis(fd.getFieldType(), right));
            default -> throw new IllegalArgumentException("Field is not numeric: " + fd.getFieldName());
        };
    }

    private static boolean isNumericField(ShaclIndexMapping.FieldDef fd) {
        return switch (fd.getFieldType()) {
            case INT, LONG, DOUBLE, TEMPORAL -> true;
            default -> false;
        };
    }

    private SubjectVars parseSubjectVars(PropFuncArg argSubject) {
        List<Node> subjList = argSubject.getArgList();
        if (subjList.size() != 5) {
            throw new QueryExecException("Subject must have exactly 5 variables: (field value low high count)");
        }
        Node fieldNode = requireVariable(subjList.get(0), "Field", argSubject);
        return new SubjectVars(
            fieldNode,
            requireVariable(subjList.get(1), "Value", argSubject),
            requireVariable(subjList.get(2), "Low", argSubject),
            requireVariable(subjList.get(3), "High", argSubject),
            requireVariable(subjList.get(4), "Count", argSubject));
    }

    private Node requireVariable(Node node, String label, PropFuncArg argSubject) {
        if (!node.isVariable()) {
            throw new QueryExecException(label + " must be a variable: " + argSubject);
        }
        return node;
    }

    private static class FacetArgs {
        final String indexSelector;
        final List<String> searchFields;
        final String queryString;
        final FacetRequest facetRequest;
        final CqlExpression cqlFilter;
        final int maxValues;
        final int minCount;

        FacetArgs(String indexSelector, List<String> searchFields, String queryString, FacetRequest facetRequest,
                  CqlExpression cqlFilter, int maxValues, int minCount) {
            this.indexSelector = indexSelector;
            this.searchFields = searchFields;
            this.queryString = queryString;
            this.facetRequest = facetRequest;
            this.cqlFilter = cqlFilter;
            this.maxValues = maxValues;
            this.minCount = minCount;
        }
    }

    private static class SubjectVars {
        final Node fieldNode;
        final Node valueNode;
        final Node lowNode;
        final Node highNode;
        final Node countNode;

        SubjectVars(Node fieldNode, Node valueNode, Node lowNode, Node highNode, Node countNode) {
            this.fieldNode = fieldNode;
            this.valueNode = valueNode;
            this.lowNode = lowNode;
            this.highNode = highNode;
            this.countNode = countNode;
        }
    }
}
