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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.codelibs.fess.ds.callback.IndexUpdateCallback;
import org.codelibs.fess.ds.salesforce.SalesforceClient.ConnectionProvider;
import org.codelibs.fess.ds.salesforce.api.SearchData;
import org.codelibs.fess.ds.salesforce.api.SearchLayout;
import org.codelibs.fess.entity.DataStoreParams;
import org.codelibs.fess.helper.CrawlerStatsHelper;
import org.codelibs.fess.helper.SystemHelper;
import org.codelibs.fess.opensearch.config.exentity.DataConfig;
import org.codelibs.fess.util.ComponentUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.objenesis.ObjenesisStd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * Verifies that no credential reaches the log, even with every level enabled.
 */
public class SalesforceCredentialLogTest extends UnitDsTestCase {

    private static final String SESSION_ID = "SessionIdMarker1";
    private static final String PASSWORD = "PasswordMarker2";
    private static final String SECURITY_TOKEN = "SecurityTokenMarker3";
    private static final String CLIENT_SECRET = "ClientSecretMarker4";
    private static final String PRIVATE_KEY = "PrivateKeyMarker5";

    private static final String[] SECRETS = { SESSION_ID, PASSWORD, SECURITY_TOKEN, CLIENT_SECRET, PRIVATE_KEY };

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
    }

    @Test
    public void test_connecting_doesNotLogTheSessionId() throws Exception {
        assertConnectingDoesNotLogSecrets("oauth_password");
    }

    @Test
    public void test_connecting_withClientCredentials_doesNotLogSecrets() throws Exception {
        assertConnectingDoesNotLogSecrets("oauth_client_credentials");
    }

    private void assertConnectingDoesNotLogSecrets(final String authType) throws Exception {
        final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        final String baseUrl = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
        server.createContext("/services/oauth2/token", exchange -> {
            final byte[] bytes = ("{\"access_token\":\"" + SESSION_ID + "\",\"instance_url\":\"" + baseUrl + "\",\"id\":\"i\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            final DataStoreParams paramMap = credentialParams();
            paramMap.put("base_url", baseUrl);
            paramMap.put("auth_type", authType);

            final List<String> messages = captureAll(ConnectionProvider.class, () -> new ConnectionProvider(paramMap));

            assertNoSecrets(messages);
            assertTrue("the endpoint diagnostics must stay: " + messages,
                    messages.stream().anyMatch(m -> m.startsWith("Rest Endpoint : " + baseUrl)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void test_processSearchData_doesNotLogCredentialParameters() throws Exception {
        final SalesforceClient client = new ObjenesisStd().newInstance(SalesforceClient.class);
        final Field field = SalesforceClient.class.getDeclaredField("instanceUrl");
        field.setAccessible(true);
        field.set(client, "https://example.my.salesforce.com");
        final String json = "{\"Id\":\"001A\",\"Name\":\"RecordName\",\"CreatedDate\":1,\"LastModifiedDate\":2}";
        final SearchData data = new SearchData("Account", new ObjectMapper().readTree(json), new SearchLayout("Name", null, null, null));
        final DataStoreParams paramMap = credentialParams();
        final List<Map<String, Object>> stored = new ArrayList<>();
        final IndexUpdateCallback callback = new IndexUpdateCallback() {
            @Override
            public void store(final DataStoreParams params, final Map<String, Object> dataMap) {
                stored.add(dataMap);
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

        final List<String> messages = captureAll(SalesforceDataStore.class, () -> new SalesforceDataStore()
                .processSearchData(new DataConfig(), callback, new HashMap<>(), paramMap, new HashMap<>(), new HashMap<>(), data, client));

        assertEquals("the record must be stored", 1, stored.size());
        assertNoSecrets(messages);
        assertTrue("the other parameters and the record must stay in the diagnostics: " + messages,
                messages.stream().anyMatch(m -> m.startsWith("resultMap: ") && m.contains("user@example.com") && m.contains("RecordName")));
    }

    @Test
    public void test_processSearchData_withholdsCredentialsFromScripts() throws Exception {
        final SalesforceClient client = new ObjenesisStd().newInstance(SalesforceClient.class);
        final Field field = SalesforceClient.class.getDeclaredField("instanceUrl");
        field.setAccessible(true);
        field.set(client, "https://example.my.salesforce.com");
        final String json = "{\"Id\":\"001A\",\"Name\":\"RecordName\",\"CreatedDate\":1,\"LastModifiedDate\":2}";
        final SearchData data = new SearchData("Account", new ObjectMapper().readTree(json), new SearchLayout("Name", null, null, null));
        final List<Map<String, Object>> stored = new ArrayList<>();
        // a script which names a variable gets its value
        final SalesforceDataStore store = new SalesforceDataStore() {
            @Override
            protected Object convertValue(final String scriptType, final String template, final Map<String, Object> resultMap) {
                return resultMap.get(template);
            }
        };
        final Map<String, String> scriptMap = new HashMap<>();
        List.of("username", "password", "security_token", "client_secret", "private_key").forEach(name -> scriptMap.put(name, name));

        store.processSearchData(new DataConfig(), new TestCallback(stored::add), new HashMap<>(), credentialParams(), scriptMap,
                new HashMap<>(), data, client);

        assertEquals(List.of(Map.of("username", "user@example.com")), stored);
    }

    private static DataStoreParams credentialParams() {
        final DataStoreParams paramMap = new DataStoreParams();
        paramMap.put("username", "user@example.com");
        paramMap.put("password", PASSWORD);
        paramMap.put("security_token", SECURITY_TOKEN);
        paramMap.put("client_id", "client-id");
        paramMap.put("client_secret", CLIENT_SECRET);
        paramMap.put("private_key", PRIVATE_KEY);
        return paramMap;
    }

    private void assertNoSecrets(final List<String> messages) {
        for (final String secret : SECRETS) {
            assertFalse("a credential reached the log: " + messages, messages.stream().anyMatch(m -> m.contains(secret)));
        }
    }

    private static List<String> captureAll(final Class<?> loggerClass, final Runnable action) {
        final List<String> messages = Collections.synchronizedList(new ArrayList<>());
        final org.apache.logging.log4j.core.Logger coreLogger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger(loggerClass);
        final Level level = coreLogger.getLevel();
        final AbstractAppender appender =
                new AbstractAppender("test-salesforce-credential-log-capture", null, null, false, Property.EMPTY_ARRAY) {
                    @Override
                    public void append(final LogEvent event) {
                        messages.add(event.getMessage().getFormattedMessage());
                    }
                };
        appender.start();
        coreLogger.addAppender(appender);
        coreLogger.setLevel(Level.ALL);
        try {
            action.run();
        } finally {
            coreLogger.setLevel(level);
            coreLogger.removeAppender(appender);
            appender.stop();
        }
        return messages;
    }
}
