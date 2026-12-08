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

package org.apache.jena.query.text.assembler;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;

import org.apache.jena.assembler.Assembler;
import org.apache.jena.query.text.TextIndex;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.sys.JenaSystem;
import org.junit.jupiter.api.Test;

/**
 * A field IRI is either a root field or a nested field in the whole index.
 * <p>
 * The read path decides how to search a field from the field alone
 * ({@code ShaclIndexMapping.findNestedDefForFieldName}): a field that any {@code idx:nested}
 * block declares is searched on child documents. A root occurrence of the same field in
 * another shape is then never matched, so a filter on it drops those entities. The
 * assembler rejects such a configuration.
 */
public class TestRootAndNestedField {

    static {
        JenaSystem.init();
    }

    private static final String PREFIXES = """
        PREFIX :      <http://example.org/config#>
        PREFIX field: <urn:jena:lucene:field#>
        PREFIX rdf:   <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
        PREFIX text:  <http://jena.apache.org/text#>
        PREFIX idx:   <urn:jena:lucene:index#>
        PREFIX sh:    <http://www.w3.org/ns/shacl#>
        PREFIX ex:    <http://example.org/>

        :index rdf:type text:TextIndexShacl ;
            text:directory "mem" ;
            text:shapes ( :SiteShape :SurveyShape ) .

        field:country idx:fieldName "country" ; idx:fieldType idx:KeywordField ; idx:facetable true .
        field:name    idx:fieldName "name"    ; idx:fieldType idx:TextField ; idx:defaultSearch true .
        """;

    @Test
    public void fieldAtRootInOneShapeAndNestedInAnotherIsRejected() {
        String config = PREFIXES + """
            :SiteShape sh:targetClass ex:Site ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                sh:property [ idx:field field:country ; sh:path ex:country ] .

            :SurveyShape sh:targetClass ex:Survey ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                idx:nested [
                    idx:joinPath ex:site ;
                    idx:property [ idx:field field:country ; sh:path ex:country ]
                ] .
            """;
        Exception ex = assertThrows(Exception.class, () -> open(config).close());
        assertTrue(messages(ex).contains("urn:jena:lucene:field#country"), messages(ex));
        assertTrue(messages(ex).contains("both at root and inside idx:nested"), messages(ex));
    }

    @Test
    public void fieldAtRootAndNestedInOneShapeIsRejected() {
        String config = PREFIXES + """
            :SiteShape sh:targetClass ex:Site ;
                sh:property [ idx:field field:name ; sh:path ex:name ] .

            :SurveyShape sh:targetClass ex:Survey ;
                sh:property [ idx:field field:country ; sh:path ex:country ] ;
                idx:nested [
                    idx:joinPath ex:site ;
                    idx:property [ idx:field field:country ; sh:path ex:country ]
                ] .
            """;
        Exception ex = assertThrows(Exception.class, () -> open(config).close());
        assertTrue(messages(ex).contains("both at root and inside idx:nested"), messages(ex));
    }

    @Test
    public void fieldAtRootInTwoShapesLoads() {
        String config = PREFIXES + """
            :SiteShape sh:targetClass ex:Site ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                sh:property [ idx:field field:country ; sh:path ex:country ] .

            :SurveyShape sh:targetClass ex:Survey ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                sh:property [ idx:field field:country ; sh:path ( ex:site ex:country ) ] .
            """;
        assertDoesNotThrow(() -> open(config).close());
    }

    @Test
    public void fieldNestedInTwoShapesLoads() {
        String config = PREFIXES + """
            :SiteShape sh:targetClass ex:Site ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                idx:nested [
                    idx:joinPath ex:visit ;
                    idx:property [ idx:field field:country ; sh:path ex:country ]
                ] .

            :SurveyShape sh:targetClass ex:Survey ;
                sh:property [ idx:field field:name ; sh:path ex:name ] ;
                idx:nested [
                    idx:joinPath ex:site ;
                    idx:property [ idx:field field:country ; sh:path ex:country ]
                ] .
            """;
        assertDoesNotThrow(() -> open(config).close());
    }

    private static TextIndex open(String turtle) {
        Model model = ModelFactory.createDefaultModel();
        model.read(new StringReader(turtle), null, "TTL");
        Resource index = model.createResource("http://example.org/config#index");
        return (TextIndex) Assembler.general().open(index);
    }

    private static String messages(Throwable ex) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = ex; t != null; t = t.getCause()) {
            sb.append(t.getMessage()).append('\n');
        }
        return sb.toString();
    }
}
