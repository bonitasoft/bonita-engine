/**
 * Copyright (C) 2026 Bonitasoft S.A.
 * Bonitasoft, 32 rue Gustave Eiffel - 38000 Grenoble
 * This library is free software; you can redistribute it and/or modify it under the terms
 * of the GNU Lesser General Public License as published by the Free Software Foundation
 * version 2.1 of the License.
 * This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, write to the Free Software Foundation, Inc., 51 Franklin Street, Fifth
 * Floor, Boston, MA 02110-1301, USA.
 **/
package org.bonitasoft.console.common.server.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Checks the web.xml of the module that runs the test (the working directory is the module directory).
 */
public class RequestBodySizeFilterMappingTest {

    private static final String FILTER_NAME = "RequestBodySizeFilter";

    /** They only handle the session, the access logs, the id of the request and the headers of the response */
    private static final List<String> FILTERS_THAT_DO_NOT_READ_THE_BODY = List.of("bypassSpringSessionFilter",
            "springSessionRepositoryFilter", "accessLogFilterStdout", "accessLogFilterFiles", "RequestIdFilter",
            "NoCacheFilter", "FrameSecurityFilter", "ContentTypeSecurityFilter");

    @Test
    void webXml_should_declare_the_filter() throws Exception {
        assertThat(texts(getWebXml().getDocumentElement(), "filter-class"))
                .contains(RequestBodySizeFilter.class.getName());
    }

    @Test
    void webXml_should_map_the_filter_on_every_request() throws Exception {
        Element mapping = getFilterMappings().stream().filter(m -> FILTER_NAME.equals(getFilterName(m)))
                .findFirst().orElseThrow();

        assertThat(texts(mapping, "url-pattern")).containsExactly("/*");
        // forwards keep the limited request. No dispatcher means REQUEST only
        assertThat(texts(mapping, "dispatcher")).isSubsetOf("REQUEST");
    }

    @Test
    void webXml_should_map_the_filter_before_the_filters_that_may_read_the_body() throws Exception {
        List<String> previousFilters = new ArrayList<>();
        for (Element mapping : getFilterMappings()) {
            if (FILTER_NAME.equals(getFilterName(mapping))) {
                break;
            }
            previousFilters.add(getFilterName(mapping));
        }

        assertThat(previousFilters).isSubsetOf(FILTERS_THAT_DO_NOT_READ_THE_BODY);
    }

    private static List<Element> getFilterMappings() throws Exception {
        return elements(getWebXml().getDocumentElement(), "filter-mapping");
    }

    private static String getFilterName(Element mapping) {
        return texts(mapping, "filter-name").get(0);
    }

    private static Document getWebXml() throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(Path.of("src/main/webapp/WEB-INF/web.xml").toFile());
    }

    private static List<String> texts(Element parent, String tagName) {
        return elements(parent, tagName).stream().map(element -> element.getTextContent().trim()).toList();
    }

    private static List<Element> elements(Element parent, String tagName) {
        NodeList nodes = parent.getElementsByTagName(tagName);
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            elements.add((Element) nodes.item(i));
        }
        return elements;
    }
}
