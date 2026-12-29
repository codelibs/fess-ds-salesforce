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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

public class SearchDataTest {

    private static SearchData create(final String fields, final SearchLayout layout) throws JsonProcessingException {
        final String json = "{\"Id\":\"001A\",\"CreatedDate\":1,\"LastModifiedDate\":2" + fields + "}";
        return new SearchData("Account", new ObjectMapper().readTree(json), layout);
    }

    @Test
    public void test_nullFields_areEmpty() throws Exception {
        final SearchData data = create(",\"Name\":null,\"Body\":null,\"Note\":\"note\",\"Photo\":null",
                new SearchLayout("Name", List.of("Body", "Note"), List.of("Body"), "Photo"));

        assertEquals("", data.getTitle());
        assertEquals("note", data.getContent());
        assertEquals("", data.getDescription());
        assertEquals("", data.getThumbnail());
    }

    @Test
    public void test_missingFields_areEmpty() throws Exception {
        final SearchData data =
                create(",\"Note\":\"note\"", new SearchLayout("Name", List.of("Body", "Note"), List.of("Owner.Name"), "Photo"));

        assertEquals("", data.getTitle());
        assertEquals("note", data.getContent());
        assertEquals("", data.getDescription());
        assertEquals("", data.getThumbnail());
    }

    @Test
    public void test_fieldNames_ignoreCase() throws Exception {
        final SearchData data = create(",\"Name\":\"name\",\"Body\":\"body\",\"PhotoUrl\":\"/photo\"",
                new SearchLayout("name", List.of("name", "BODY"), List.of("body"), "photourl"));

        assertEquals("name", data.getTitle());
        assertEquals("name\nbody", data.getContent());
        assertEquals("body", data.getDescription());
        assertEquals("/photo", data.getThumbnail());
    }

    @Test
    public void test_noTitleField() throws Exception {
        final SearchData data = create("", new SearchLayout(null, List.of(), List.of(), null));

        assertEquals("", data.getTitle());
        assertEquals("", data.getThumbnail());
    }
}
