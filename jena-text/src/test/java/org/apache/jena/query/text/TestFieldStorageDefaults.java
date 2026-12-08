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

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.*;

import org.apache.jena.assembler.Assembler;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.*;
import org.apache.jena.rdf.model.*;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sys.JenaSystem;
import org.apache.jena.system.Txn;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A field is stored only when its definition says {@code idx:stored true}; the index keeps no
 * datatype or language tag, so {@code luc:fields} returns each value as Lucene holds it, typed
 * from the field. {@code idx:storeLiteralMetadata} is no longer part of the configuration: a
 * definition that still carries it loads, and the property is ignored.
 */
public class TestFieldStorageDefaults {

    static {
        JenaSystem.init();
        TextQuery.init();
    }

    private static final String NS = "http://example.org/";
    private static final String FIELD = "urn:jena:lucene:field#";

    private static final String CONFIG =
        "@prefix idx:   <urn:jena:lucene:index#> .\n"
        + "@prefix field: <" + FIELD + "> .\n"
        + "@prefix sh:    <http://www.w3.org/ns/shacl#> .\n"
        + "@prefix text:  <http://jena.apache.org/text#> .\n"
        + "@prefix ja:    <http://jena.hpl.hp.com/2005/11/Assembler#> .\n"
        + "@prefix rdf:   <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .\n"
        + "@prefix ex:    <" + NS + "> .\n"
        + "field:title    idx:fieldName \"title\" ; idx:fieldType idx:TextField ; idx:defaultSearch true .\n"
        + "field:shown    idx:fieldName \"shown\" ; idx:fieldType idx:TextField ; idx:stored true .\n"
        + "field:code     idx:fieldName \"code\" ; idx:fieldType idx:KeywordField .\n"
        + "field:langKw   idx:fieldName \"langKw\" ; idx:fieldType idx:KeywordField ; idx:stored true ;"
        + " idx:storeLiteralMetadata true .\n"
        + "field:when     idx:fieldName \"when\" ; idx:fieldType idx:TemporalField ; idx:sortable true ;"
        + " idx:stored true .\n"
        + "ex:DocShape\n"
        + "    sh:targetClass ex:Doc ;\n"
        + "    sh:property [ idx:field field:title ; sh:path ex:title ] ;\n"
        + "    sh:property [ idx:field field:shown ; sh:path ex:shown ] ;\n"
        + "    sh:property [ idx:field field:code ; sh:path ex:code ] ;\n"
        + "    sh:property [ idx:field field:langKw ; sh:path ex:langKw ] ;\n"
        + "    sh:property [ idx:field field:when ; sh:path ex:when ] .\n"
        + "ex:dataset rdf:type text:TextDataset ;\n"
        + "    text:dataset ex:base ;\n"
        + "    text:index ex:index .\n"
        + "ex:base rdf:type ja:MemoryDataset .\n"
        + "ex:index rdf:type text:TextIndexShacl ;\n"
        + "    text:directory \"mem\" ;\n"
        + "    text:shapes ( ex:DocShape ) .\n";

    private Dataset dataset;

    @BeforeEach
    public void setUp() {
        Model config = ModelFactory.createDefaultModel();
        config.read(new StringReader(CONFIG), null, "TTL");
        dataset = (Dataset) Assembler.general().open(config.getResource(NS + "dataset"));
        Txn.executeWrite(dataset, () -> {
            Model m = dataset.getDefaultModel();
            Resource e1 = m.createResource(NS + "e1");
            e1.addProperty(RDF.type, m.createResource(NS + "Doc"));
            e1.addProperty(m.createProperty(NS + "title"), "alpha one");
            e1.addProperty(m.createProperty(NS + "shown"), "Café au lait");
            e1.addProperty(m.createProperty(NS + "code"), "C1");
            e1.addProperty(m.createProperty(NS + "langKw"), m.createLiteral("chat", "fr"));
            e1.addProperty(m.createProperty(NS + "when"),
                m.createTypedLiteral("2020-01-01T10:00:00+05:00", XSDDatatype.XSDdateTime));
        });
    }

    @AfterEach
    public void tearDown() {
        if (dataset != null) {
            dataset.close();
        }
    }

    /** The values {@code luc:fields} returns for e1 on one field. */
    private Set<Node> valuesOfE1(String fieldLocal) {
        String q = "PREFIX luc: <urn:jena:lucene:index#>\nPREFIX field: <" + FIELD + ">\n"
            + "SELECT ?v WHERE {\n"
            + "  (?hit) luc:query (\"default\" \"default\" \"alpha\" \"\" \"\" 10 0) .\n"
            + "  (?hit field:" + fieldLocal + " ?v) luc:fields () .\n}";
        return Txn.calculateRead(dataset, () -> {
            try (QueryExecution qe = QueryExecution.dataset(dataset).query(q).build()) {
                Set<Node> values = new HashSet<>();
                ResultSet rs = qe.execSelect();
                while (rs.hasNext()) {
                    Binding b = rs.nextBinding();
                    values.add(b.get("v"));
                }
                return values;
            }
        });
    }

    @Test
    public void fieldWithoutIdxStoredIsNotStored() {
        for (String field : List.of("title", "code")) {
            QueryExecException ex = assertThrows(QueryExecException.class, () -> valuesOfE1(field),
                field + " does not say idx:stored, so luc:fields has nothing to return");
            assertTrue(ex.getMessage().contains("idx:stored false"), ex.getMessage());
        }
    }

    @Test
    public void fieldWithIdxStoredReturnsItsValue() {
        assertEquals(Set.of(NodeFactory.createLiteralString("Café au lait")), valuesOfE1("shown"));
    }

    @Test
    public void storeLiteralMetadataIsIgnoredAndNoLanguageTagIsKept() {
        assertEquals(Set.of(NodeFactory.createLiteralString("chat")), valuesOfE1("langKw"),
            "the value comes back as Lucene holds it, without its language tag");
    }

    @Test
    public void temporalFieldLoadsWithoutLiteralMetadataAndIsTypedFromItsLexicalForm() {
        assertEquals(Set.of(NodeFactory.createLiteralDT("2020-01-01T10:00:00+05:00", XSDDatatype.XSDdateTime)),
            valuesOfE1("when"));
    }
}
