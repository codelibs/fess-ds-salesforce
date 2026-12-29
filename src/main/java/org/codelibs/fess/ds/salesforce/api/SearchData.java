/*
 * Copyright 2012-2025 CodeLibs Project and the Others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package org.codelibs.fess.ds.salesforce.api;

import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Collectors;

import org.codelibs.core.lang.StringUtil;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Represents a search data object retrieved from Salesforce.
 */
public class SearchData {
    /** The type of the SObject. */
    protected String type;
    /** The ID of the SObject. */
    protected String id;
    /** The title of the search data. */
    protected String title;
    /** The content of the search data. */
    protected String content;
    /** The description of the search data. */
    protected String description;
    /** The creation date of the SObject. */
    protected Date created;
    /** The last modified date of the SObject. */
    protected Date lastModified;
    /** The thumbnail URL of the search data. */
    protected String thumbnail;

    /**
     * Constructs a new SearchData object.
     *
     * @param type The type of the SObject.
     * @param node The JSON node representing the SObject.
     * @param obj The search layout.
     */
    public SearchData(final String type, final JsonNode node, final SearchLayout obj) {
        this.type = type;
        this.id = node.get(obj.getId()).asText();
        this.title = getValue(node, obj.getTitle());
        this.content = joinValues(node, obj.getContents());
        this.description = joinValues(node, obj.getDescriptions());
        this.created = new Date(node.get(obj.getCreated()).asLong());
        this.lastModified = new Date(node.get(obj.getLastModified()).asLong());
        this.thumbnail = getValue(node, obj.getThumbnail());
    }

    private static String joinValues(final JsonNode node, final List<String> names) {
        if (names == null) {
            return StringUtil.EMPTY;
        }
        return names.stream().map(name -> getValue(node, name)).filter(StringUtil::isNotEmpty).collect(Collectors.joining("\n"));
    }

    /**
     * Returns the value of a field, or an empty string if it is null or not in the record. SOQL field names are not
     * case-sensitive, and the record names its fields as the object defines them, not as they were configured.
     */
    private static String getValue(final JsonNode node, final String name) {
        if (name == null) {
            return StringUtil.EMPTY;
        }
        JsonNode value = node.get(name);
        for (final Iterator<String> names = node.fieldNames(); value == null && names.hasNext();) {
            final String fieldName = names.next();
            if (fieldName.equalsIgnoreCase(name)) {
                value = node.get(fieldName);
            }
        }
        return value == null || value.isNull() ? StringUtil.EMPTY : value.asText();
    }

    /**
     * Returns the type of the SObject.
     *
     * @return The type.
     */
    public String getType() {
        return type;
    }

    /**
     * Returns the ID of the SObject.
     *
     * @return The ID.
     */
    public String getId() {
        return id;
    }

    /**
     * Returns the title of the search data.
     *
     * @return The title.
     */
    public String getTitle() {
        return title;
    }

    /**
     * Returns the content of the search data.
     *
     * @return The content.
     */
    public String getContent() {
        return content;
    }

    /**
     * Returns the description of the search data.
     *
     * @return The description.
     */
    public String getDescription() {
        return description;
    }

    /**
     * Returns the creation date of the SObject.
     *
     * @return The creation date.
     */
    public Date getCreated() {
        return created;
    }

    /**
     * Returns the last modified date of the SObject.
     *
     * @return The last modified date.
     */
    public Date getLastModified() {
        return lastModified;
    }

    /**
     * Returns the thumbnail URL of the search data.
     *
     * @return The thumbnail URL.
     */
    public String getThumbnail() {
        return thumbnail;
    }
}