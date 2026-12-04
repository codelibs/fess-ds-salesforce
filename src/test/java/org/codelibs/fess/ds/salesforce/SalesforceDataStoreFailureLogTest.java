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
package org.codelibs.fess.ds.salesforce;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.codelibs.fess.app.service.FailureUrlService;
import org.codelibs.fess.crawler.exception.CrawlingAccessException;
import org.codelibs.fess.ds.callback.IndexUpdateCallback;
import org.codelibs.fess.ds.salesforce.api.SearchData;
import org.codelibs.fess.ds.salesforce.api.SearchLayout;
import org.codelibs.fess.entity.DataStoreParams;
import org.codelibs.fess.helper.CrawlerStatsHelper;
import org.codelibs.fess.helper.SystemHelper;
import org.codelibs.fess.opensearch.config.exentity.CrawlingConfig;
import org.codelibs.fess.opensearch.config.exentity.DataConfig;
import org.codelibs.fess.opensearch.config.exentity.FailureUrl;
import org.codelibs.fess.util.ComponentUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.objenesis.ObjenesisStd;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Pins what is written to the log when one record fails: the value the failure URL record is stored
 * under and the exception, never the field values of the data map.
 */
public class SalesforceDataStoreFailureLogTest extends UnitDsTestCase {

    private static final String INSTANCE_URL = "https://example.my.salesforce.com";

    private static final String SECRET = "SECRET-MARKER";

    private final List<String> failureUrls = new ArrayList<>();

    @Override
    protected String prepareConfigFile() {
        return "test_app.xml";
    }

    @Override
    protected boolean isSuppressTestCaseTransaction() {
        return true;
    }

    @Override
    public void setUp(final TestInfo testInfo) throws Exception {
        super.setUp(testInfo);
        ComponentUtil.register(new SystemHelper(), "systemHelper");
        final CrawlerStatsHelper crawlerStatsHelper = new CrawlerStatsHelper();
        crawlerStatsHelper.init();
        ComponentUtil.register(crawlerStatsHelper, "crawlerStatsHelper");
        ComponentUtil.register(new FailureUrlService() {
            @Override
            public FailureUrl store(final CrawlingConfig crawlingConfig, final String errorName, final String url, final Throwable e) {
                failureUrls.add(url);
                return null;
            }
        }, FailureUrlService.class.getCanonicalName());
    }

    @Test
    public void test_processSearchData_logsNoFieldValueOfAFailedRecord() throws Exception {
        final SalesforceClient client = newClient();
        final String json = "{\"Id\":\"001A\",\"Name\":\"name\",\"CreatedDate\":1,\"LastModifiedDate\":2}";
        final SearchData data = new SearchData("Account", new ObjectMapper().readTree(json), new SearchLayout("Name", null, null, null));

        for (final RuntimeException failure : List.of(new CrawlingAccessException("not accessible"),
                new IllegalStateException("rejected"))) {
            failureUrls.clear();
            final Map<String, Object> defaultDataMap = new HashMap<>();
            defaultDataMap.put("content", SECRET);

            final List<LogEvent> events = captureWarnings(() -> new SalesforceDataStore().processSearchData(new DataConfig(),
                    failingCallback(failure), new HashMap<>(), new DataStoreParams(), new HashMap<>(), defaultDataMap, data, client));

            assertEquals(List.of(INSTANCE_URL + "/001A"), failureUrls);
            final List<String> messages = events.stream().map(e -> e.getMessage().getFormattedMessage()).collect(Collectors.toList());
            assertEquals("one warning for one failed record, got " + messages, 1, events.size());
            assertFalse("a field value reached the log: " + messages, messages.get(0).contains(SECRET));
            assertTrue("the warning must name the record: " + messages, messages.get(0).endsWith(failureUrls.get(0)));
            assertEquals(Level.WARN, events.get(0).getLevel());
            assertSame("the exception must stay attached", failure, events.get(0).getThrown());
        }
    }

    private static IndexUpdateCallback failingCallback(final RuntimeException failure) {
        return new IndexUpdateCallback() {
            @Override
            public void store(final DataStoreParams paramMap, final Map<String, Object> dataMap) {
                throw failure;
            }

            @Override
            public long getDocumentSize() {
                return 0;
            }

            @Override
            public long getExecuteTime() {
                return 0;
            }

            @Override
            public void commit() {
                // do nothing
            }
        };
    }

    private static SalesforceClient newClient() throws Exception {
        // The constructor connects to Salesforce; only getInstanceUrl() is needed here.
        final SalesforceClient client = new ObjenesisStd().newInstance(SalesforceClient.class);
        final Field field = SalesforceClient.class.getDeclaredField("instanceUrl");
        field.setAccessible(true);
        field.set(client, INSTANCE_URL);
        return client;
    }

    private static List<LogEvent> captureWarnings(final Runnable action) {
        final List<LogEvent> events = Collections.synchronizedList(new ArrayList<>());
        final org.apache.logging.log4j.core.Logger coreLogger =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(SalesforceDataStore.class);
        final AbstractAppender appender =
                new AbstractAppender("test-salesforce-failure-log-capture", null, null, false, Property.EMPTY_ARRAY) {
                    @Override
                    public void append(final LogEvent event) {
                        if (event.getLevel().isMoreSpecificThan(Level.WARN)) {
                            events.add(event.toImmutable());
                        }
                    }
                };
        appender.start();
        coreLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            coreLogger.removeAppender(appender);
            appender.stop();
        }
        return events;
    }
}
