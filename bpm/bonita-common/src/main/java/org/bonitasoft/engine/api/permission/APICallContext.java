/**
 * Copyright (C) 2019 Bonitasoft S.A.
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
package org.bonitasoft.engine.api.permission;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Context of a call made on a REST API
 *
 * @author Baptiste Mesta
 */
public class APICallContext implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String FILTER_KEY = "f";
    public static final String SEARCH_TERM_KEY = "s";
    public static final String DELIMITER = "&";
    /**
     * A servlet container stops reading the parameters of a request after a number of them, 1000 at the lowest by
     * default.
     */
    private static final int MAX_PARAMETER_COUNT = 1000;

    /*
     * The http method
     */
    private String method;

    /*
     * the api name
     */
    private String apiName;

    /*
     * the resource name
     */
    private String resourceName;

    /*
     * id of the resource, can be multiple
     */
    private String resourceId;

    /*
     * query string of the api call
     */
    private String queryString;

    /*
     * body of the api call
     */
    private String body;
    private Map<String, String> filters = new HashMap<>();
    private final Map<String, String[]> parameters = new HashMap<>();
    private String searchTerm;
    private boolean invalidQueryString;

    /**
     * @param method
     *        the HTTP method
     * @param apiName
     *        the name of the api
     * @param resourceName
     *        the name of the resource
     * @param resourceId
     *        the id (or multiple id) of the resource if specified
     */
    public APICallContext(String method, String apiName, String resourceName, String resourceId) {
        this(method, apiName, resourceName, resourceId, null, null);
    }

    /**
     * @param method
     *        the HTTP method
     * @param apiName
     *        the name of the api
     * @param resourceName
     *        the name of the resource
     * @param resourceId
     *        the id (or multiple id) of the resource if specified
     * @param queryString
     *        the query string of the api context if specified
     * @param body
     *        the body string of the api context if specified
     */
    public APICallContext(String method, String apiName, String resourceName, String resourceId, String queryString,
            String body) {
        this.method = method;
        this.apiName = apiName;
        this.resourceName = resourceName;
        this.resourceId = resourceId;
        this.queryString = queryString;
        parseQueryString(queryString);
        this.body = body;
    }

    private void parseQueryString(String queryString) {
        filters = new HashMap<>();
        parameters.clear();
        searchTerm = null;
        invalidQueryString = false;
        if (queryString == null) {
            return;
        }
        try {
            readParameters(queryString);
        } catch (IllegalArgumentException e) {
            // the resources may read this query string differently: nothing of it can be trusted
            filters.clear();
            parameters.clear();
            searchTerm = null;
            invalidQueryString = true;
        }
    }

    /**
     * Reads the parameters as the resources get them, from the servlet container or from Restlet: names and values
     * are decoded, a parameter may have a blank value, the first search term and the last value of a filter are used.
     *
     * @throws IllegalArgumentException if the servlet container and Restlet do not read the query string the same way
     */
    private void readParameters(String queryString) {
        int parameterCount = 0;
        for (String element : queryString.split(DELIMITER)) {
            if (element.isEmpty()) {
                continue;
            }
            if (++parameterCount > MAX_PARAMETER_COUNT) {
                throw new IllegalArgumentException("Too many parameters");
            }
            int indexOfEquals = element.indexOf('=');
            if (indexOfEquals == 0) {
                throw new IllegalArgumentException("Parameter without name");
            }
            String key = decode(indexOfEquals < 0 ? element : element.substring(0, indexOfEquals));
            String value = indexOfEquals < 0 ? "" : decode(element.substring(indexOfEquals + 1));
            if (FILTER_KEY.equals(key)) {
                addFilter(value);
            } else if (SEARCH_TERM_KEY.equals(key) && !parameters.containsKey(key) && !value.isEmpty()) {
                searchTerm = value;
            }
            String[] currentValue = parameters.get(key);
            if (currentValue != null) {
                String[] newValue = Arrays.copyOf(currentValue, currentValue.length + 1);
                newValue[currentValue.length] = value;
                parameters.put(key, newValue);
            } else {
                parameters.put(key, new String[] { value });
            }
        }
    }

    /**
     * Decodes a name or a value of the query string: percent-encoded UTF-8 bytes, and + for a space.
     *
     * @throws IllegalArgumentException on an invalid escape sequence or a character that is not ASCII
     */
    private static String decode(String encoded) {
        byte[] bytes = new byte[encoded.length()];
        int length = 0;
        for (int i = 0; i < encoded.length(); i++) {
            char c = encoded.charAt(i);
            if (c == '%') {
                if (i + 2 >= encoded.length()) {
                    throw new IllegalArgumentException("Incomplete escape sequence");
                }
                bytes[length++] = (byte) (hexDigit(encoded.charAt(i + 1)) * 16 + hexDigit(encoded.charAt(i + 2)));
                i += 2;
            } else if (c > 127) {
                throw new IllegalArgumentException("Character not encoded");
            } else {
                bytes[length++] = (byte) (c == '+' ? ' ' : c);
            }
        }
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        throw new IllegalArgumentException("Invalid escape sequence");
    }

    /**
     * The key of a filter ends at its first equals sign. A filter without value cancels the previous values of its
     * key: the resources then search without this filter.
     */
    private void addFilter(String filter) {
        int indexOfEquals = filter.indexOf('=');
        String key = indexOfEquals < 0 ? filter : filter.substring(0, indexOfEquals);
        String value = indexOfEquals < 0 ? "" : filter.substring(indexOfEquals + 1);
        if (value.isEmpty()) {
            filters.remove(key);
        } else {
            filters.put(key, value);
        }
    }

    /**
     * empty constructor
     */
    public APICallContext() {
    }

    public String getMethod() {
        return method;
    }

    /**
     * @return true if method is GET
     */
    public boolean isGET() {
        return "GET".equals(method);
    }

    /**
     * @return true if method is PUT
     */
    public boolean isPUT() {
        return "PUT".equals(method);
    }

    /**
     * @return true if method is POST
     */
    public boolean isPOST() {
        return "POST".equals(method);
    }

    /**
     * @return true if method is DELETE
     */
    public boolean isDELETE() {
        return "DELETE".equals(method);
    }

    public void setMethod(String method) {
        this.method = method;
    }

    /**
     * @return the name of API the resource is part of
     */
    public String getApiName() {
        return apiName;
    }

    public void setApiName(String apiName) {
        this.apiName = apiName;
    }

    /**
     * @return the name of the main resource (if a subresource is queried, its name will be part of the compound
     *         resource ID)
     */
    public String getResourceName() {
        return resourceName;
    }

    public void setResourceName(String resourceName) {
        this.resourceName = resourceName;
    }

    /**
     * @return the list of identifiers composing the resource ID. This is useful for compound resource IDs (the
     *         identifiers are separated with a / in the URL)
     */
    public List<String> getCompoundResourceId() {
        return resourceId == null ? Collections.emptyList() : Arrays.asList(resourceId.split("/"));
    }

    /**
     * @return the full resource ID as a string. If the resource ID is compound, it will return as it is in the URL
     *         (with a / as separator between the identifiers)
     */
    public String getResourceId() {
        return resourceId;
    }

    public void setResourceId(String resourceId) {
        this.resourceId = resourceId;
    }

    /**
     * @return the full query string, as received: not decoded
     */
    public String getQueryString() {
        return queryString;
    }

    public void setQueryString(String queryString) {
        this.queryString = queryString;
        parseQueryString(queryString);
    }

    /**
     * @return the body of the request as a String
     */
    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    /**
     * @return false if the resources may not all read the query string the same way: it has an invalid escape
     *         sequence, a character that is not encoded, a parameter without name or too many parameters. The
     *         filters, the search term and the parameters are then empty, and a permission rule is not run: the
     *         call is not authorized when its authorization depends on a rule.
     */
    public boolean isQueryStringValid() {
        return !invalidQueryString;
    }

    /**
     * @return a Map containing the filters of the request as the resources read them from the query string (f
     *         parameter): decoded, with the last value of each filter
     */
    public Map<String, String> getFilters() {
        return filters;
    }

    /**
     * @return a string containing the search term of the request as the resources read it from the query string (s
     *         parameter): decoded, the first one
     */
    public String getSearchTerm() {
        return searchTerm;
    }

    /**
     * @return a Map containing the parameters of the request as the resources read them from the query string
     *         (including the filters and search terms): names and values are decoded, in the order of the query string
     */
    public Map<String, String[]> getParameters() {
        return parameters;
    }

    @Override
    public String toString() {
        return "APICallContext{" +
                "method='" + method + '\'' +
                ", apiName='" + apiName + '\'' +
                ", resourceName='" + resourceName + '\'' +
                ", resourceId='" + resourceId + '\'' +
                ", queryString='" + queryString + '\'' +
                ", body='" + body + '\'' +
                '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (o == null || getClass() != o.getClass())
            return false;

        APICallContext that = (APICallContext) o;

        if (apiName != null ? !apiName.equals(that.apiName) : that.apiName != null)
            return false;
        if (body != null ? !body.equals(that.body) : that.body != null)
            return false;
        if (filters != null ? !filters.equals(that.filters) : that.filters != null)
            return false;
        if (parameters != null ? !parameters.equals(that.parameters) : that.parameters != null)
            return false;
        if (method != null ? !method.equals(that.method) : that.method != null)
            return false;
        if (queryString != null ? !queryString.equals(that.queryString) : that.queryString != null)
            return false;
        if (resourceId != null ? !resourceId.equals(that.resourceId) : that.resourceId != null)
            return false;
        if (resourceName != null ? !resourceName.equals(that.resourceName) : that.resourceName != null)
            return false;
        if (searchTerm != null ? !searchTerm.equals(that.searchTerm) : that.searchTerm != null)
            return false;

        return true;
    }

    @Override
    public int hashCode() {
        int result = method != null ? method.hashCode() : 0;
        result = 31 * result + (apiName != null ? apiName.hashCode() : 0);
        result = 31 * result + (resourceName != null ? resourceName.hashCode() : 0);
        result = 31 * result + (resourceId != null ? resourceId.hashCode() : 0);
        result = 31 * result + (queryString != null ? queryString.hashCode() : 0);
        result = 31 * result + (body != null ? body.hashCode() : 0);
        result = 31 * result + (filters != null ? filters.hashCode() : 0);
        result = 31 * result + (parameters != null ? parameters.hashCode() : 0);
        result = 31 * result + (searchTerm != null ? searchTerm.hashCode() : 0);
        return result;
    }
}
