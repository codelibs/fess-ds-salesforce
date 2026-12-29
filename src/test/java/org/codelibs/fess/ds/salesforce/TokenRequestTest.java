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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.codelibs.curl.CurlRequest;
import org.codelibs.fess.ds.salesforce.SalesforceClient.ConnectionProvider;
import org.codelibs.fess.ds.salesforce.api.TokenResponse;
import org.codelibs.fess.ds.salesforce.util.BulkUtil;
import org.codelibs.fess.entity.DataStoreParams;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * Verifies how the OAuth token request is sent and how its failures are reported, against a local stub server.
 */
public class TokenRequestTest {

    private static final String USERNAME = "sforce@example.com";
    private static final String PASSWORD = "PwValue&1=2 x";
    private static final String SECURITY_TOKEN = "SecTokenValue9";
    private static final String CLIENT_ID = "ClientIdValue3";
    private static final String CLIENT_SECRET = "ClientSecretValue7";

    private static final String[] SECRETS = { PASSWORD, SECURITY_TOKEN, CLIENT_SECRET };

    private HttpServer server;
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> requestMethod = new AtomicReference<>();
    private final AtomicReference<String> requestQuery = new AtomicReference<>();
    private final AtomicReference<String> requestContentType = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private volatile int responseStatus = 200;
    private volatile String responseContentType = "application/json";
    private volatile String responseBody = "{}";

    private final List<String> curlLogs = new ArrayList<>();
    private Handler curlLogHandler;
    private Logger curlLogger;
    private Level curlLogLevel;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/services/oauth2/token", exchange -> {
            requestCount.incrementAndGet();
            requestMethod.set(exchange.getRequestMethod());
            requestQuery.set(exchange.getRequestURI().getRawQuery());
            requestContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            final byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", responseContentType);
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        // curl4j logs every request verbatim at FINE through java.util.logging
        curlLogger = Logger.getLogger(CurlRequest.class.getName());
        curlLogLevel = curlLogger.getLevel();
        curlLogHandler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                synchronized (curlLogs) {
                    curlLogs.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        curlLogHandler.setLevel(Level.ALL);
        curlLogger.setLevel(Level.ALL);
        curlLogger.addHandler(curlLogHandler);
    }

    @AfterEach
    void tearDown() {
        curlLogger.removeHandler(curlLogHandler);
        curlLogger.setLevel(curlLogLevel);
        server.stop(0);
    }

    private String baseUrl() {
        return "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
    }

    private DataStoreParams passwordParams(final String baseUrl) {
        return params(baseUrl, "oauth_password");
    }

    private DataStoreParams params(final String baseUrl, final String authType) {
        final DataStoreParams params = new DataStoreParams();
        params.put("base_url", baseUrl);
        if (authType != null) {
            params.put("auth_type", authType);
        }
        params.put("username", USERNAME);
        params.put("password", PASSWORD);
        params.put("security_token", SECURITY_TOKEN);
        params.put("client_id", CLIENT_ID);
        params.put("client_secret", CLIENT_SECRET);
        return params;
    }

    private static String stackTrace(final Throwable t) {
        final StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    /** Everything an ERROR log of the thrown exception would print, plus what curl4j logged. */
    private String everythingLogged(final Throwable t) {
        final StringBuilder sb = new StringBuilder(stackTrace(t));
        synchronized (curlLogs) {
            curlLogs.forEach(sb::append);
        }
        return sb.toString();
    }

    private static void assertNoSecrets(final String text) {
        for (final String secret : SECRETS) {
            assertFalse(text.contains(secret), "raw secret leaked: " + secret + " in " + text);
            final String encoded = URLEncoder.encode(secret, StandardCharsets.UTF_8);
            assertFalse(text.contains(encoded), "encoded secret leaked: " + encoded + " in " + text);
        }
    }

    private SalesforceDataStoreException connectionFailure(final String baseUrl) {
        return assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(passwordParams(baseUrl)));
    }

    // ---- credentials are sent in the form body, not in the URL ----

    @Test
    void passwordFlowSendsCredentialsInFormBody() {
        responseBody = "{\"access_token\":\"tok\",\"instance_url\":\"https://x.example.com\",\"id\":\"i\",\"token_type\":\"Bearer\"}";
        final ConnectionProvider provider = new ConnectionProvider(passwordParams(baseUrl())) {
            @Override
            protected com.sforce.soap.partner.PartnerConnection getConnection() {
                return null;
            }

            @Override
            protected com.sforce.async.BulkConnection getBulkConnection(final com.sforce.soap.partner.PartnerConnection connection) {
                return null;
            }
        };

        final TokenResponse response = provider.getTokenResponseByPass();

        assertEquals("tok", response.getAccessToken());
        assertEquals("POST", requestMethod.get());
        assertNull(requestQuery.get(), "no credential may be in the query string");
        assertNotNull(requestContentType.get());
        assertTrue(requestContentType.get().startsWith("application/x-www-form-urlencoded"), requestContentType.get());
        final String body = requestBody.get();
        assertTrue(body.contains("grant_type=password"), body);
        assertTrue(body.contains("username=" + URLEncoder.encode(USERNAME, StandardCharsets.UTF_8)), body);
        assertTrue(body.contains("password=" + URLEncoder.encode(PASSWORD + SECURITY_TOKEN, StandardCharsets.UTF_8)), body);
        assertTrue(body.contains("client_id=" + CLIENT_ID), body);
        assertTrue(body.contains("client_secret=" + CLIENT_SECRET), body);
        assertNoSecrets(String.join("\n", curlLogs));
    }

    // ---- client credentials flow ----

    private DataStoreParams clientCredentialsParams(final String baseUrl) {
        final DataStoreParams params = new DataStoreParams();
        if (baseUrl != null) {
            params.put("base_url", baseUrl);
        }
        params.put("auth_type", "oauth_client_credentials");
        params.put("client_id", CLIENT_ID);
        params.put("client_secret", CLIENT_SECRET);
        return params;
    }

    private String connectionData(final String accessToken) {
        return "{\"access_token\":\"" + accessToken + "\",\"instance_url\":\"https://x.example.com\",\"id\":\"i\"}";
    }

    @Test
    void clientCredentialsFlowSendsOnlyClientCredentialsInFormBody() {
        responseBody = connectionData("tok");

        new ConnectionProvider(clientCredentialsParams(baseUrl()));

        assertEquals("POST", requestMethod.get());
        assertNull(requestQuery.get(), "no credential may be in the query string");
        assertTrue(requestContentType.get().startsWith("application/x-www-form-urlencoded"), requestContentType.get());
        assertEquals("grant_type=client_credentials&client_id=" + CLIENT_ID + "&client_secret=" + CLIENT_SECRET, requestBody.get());
        assertNoSecrets(String.join("\n", curlLogs));
    }

    @Test
    void clientCredentialsFlowConnectsToTheInstanceWithTheIssuedToken() {
        responseBody = connectionData("tok");

        final ConnectionProvider provider = new ConnectionProvider(clientCredentialsParams(baseUrl()));

        assertEquals("tok", provider.getBulkConnection().getConfig().getSessionId());
        assertEquals("https://x.example.com/services/async/46.0", provider.getBulkConnection().getConfig().getRestEndpoint());
        assertTrue(provider.getPartnerConnection().getConfig().getServiceEndpoint().startsWith("https://x.example.com/services/Soap/u/"));
    }

    @Test
    void clientCredentialsTokenIsRefreshed() {
        responseBody = connectionData("first");
        final ConnectionProvider provider = new ConnectionProvider(clientCredentialsParams(baseUrl()));
        responseBody = connectionData("second");

        provider.expired();

        assertEquals(2, requestCount.get());
        assertEquals("second", provider.getPartnerConnection().getConfig().getSessionId());
        assertEquals("second", provider.getBulkConnection().getConfig().getSessionId());
    }

    @Test
    void passwordTokenIsNotRefreshed() {
        responseBody = connectionData("first");
        final ConnectionProvider provider = new ConnectionProvider(passwordParams(baseUrl()));

        provider.expired();

        assertEquals(1, requestCount.get());
    }

    @Test
    void clientCredentialsFlowRequiresClientIdAndClientSecret() {
        for (final String key : new String[] { "client_id", "client_secret" }) {
            for (final String value : new String[] { null, "" }) {
                final DataStoreParams params = clientCredentialsParams(baseUrl());
                params.put(key, value);

                final SalesforceDataStoreException e =
                        assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params));

                assertTrue(e.getMessage().contains("client_id"), e.getMessage());
                assertTrue(e.getMessage().contains("client_secret"), e.getMessage());
                assertTrue(e.getMessage().contains("required"), e.getMessage());
            }
        }
        assertEquals(0, requestCount.get());
    }

    @Test
    void clientCredentialsFlowRequiresMyDomainUrl() {
        // null means the default, which is https://login.salesforce.com
        for (final String url : new String[] { null, "", "https://login.salesforce.com", "https://test.salesforce.com/",
                "https://LOGIN.salesforce.com" }) {
            final DataStoreParams params = clientCredentialsParams(url);
            // nothing may leave this host even if the URL is accepted
            params.put("proxy_host", server.getAddress().getAddress().getHostAddress());
            params.put("proxy_port", Integer.toString(server.getAddress().getPort()));

            final SalesforceDataStoreException e = assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params));

            assertTrue(e.getMessage().contains("base_url"), url + ": " + e.getMessage());
            assertTrue(e.getMessage().contains("My Domain"), url + ": " + e.getMessage());
        }
        assertEquals(0, requestCount.get());
    }

    @Test
    void clientCredentialsFlowReportsStatusAndErrorCode() {
        responseStatus = 400;
        responseBody = "{\"error\":\"invalid_grant\",\"error_description\":\"free text of the server\"}";

        final SalesforceDataStoreException e =
                assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(clientCredentialsParams(baseUrl())));

        assertTrue(e.getMessage().contains("client credentials"), e.getMessage());
        assertTrue(e.getMessage().contains("400"), e.getMessage());
        assertTrue(e.getMessage().contains("invalid_grant"), e.getMessage());
        assertFalse(e.getMessage().contains("free text"), e.getMessage());
        assertNoSecrets(everythingLogged(e));
    }

    // ---- the retiring username-password flow is warned about ----

    @Test
    void passwordFlowWarnsAboutItsRetirementAndNamesTheReplacements() {
        responseBody = connectionData("tok");

        final List<String> warnings = captureWarnings(() -> new ConnectionProvider(passwordParams(baseUrl())));

        assertEquals(1, warnings.size(), warnings.toString());
        final String warning = warnings.get(0);
        assertTrue(warning.contains("February 20, 2027"), warning);
        assertTrue(warning.contains("auth_type=oauth_client_credentials"), warning);
        assertTrue(warning.contains("auth_type=oauth_token"), warning);
        assertNoSecrets(warning);
    }

    @Test
    void passwordFlowWarnsEvenWhenSalesforceRefusesIt() {
        responseStatus = 400;
        responseBody = "{\"error\":\"invalid_grant\",\"error_description\":\"authentication failure\"}";

        final List<String> warnings = captureWarnings(() -> connectionFailure(baseUrl()));

        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void clientCredentialsFlowDoesNotWarn() {
        responseBody = connectionData("tok");

        final List<String> warnings = captureWarnings(() -> new ConnectionProvider(clientCredentialsParams(baseUrl())));

        assertEquals(List.of(), warnings);
    }

    private static List<String> captureWarnings(final Runnable action) {
        final List<String> messages = new ArrayList<>();
        final org.apache.logging.log4j.core.Logger coreLogger =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(ConnectionProvider.class);
        final AbstractAppender appender = new AbstractAppender("test-salesforce-warning-capture", null, null, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(final LogEvent event) {
                if (org.apache.logging.log4j.Level.WARN.equals(event.getLevel())) {
                    messages.add(event.getMessage().getFormattedMessage());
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
        return messages;
    }

    // ---- credentials do not reach the exception message or the log ----

    @Test
    void connectionRefusedDoesNotLeakCredentials() throws IOException {
        final int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }

        final SalesforceDataStoreException e = connectionFailure("http://127.0.0.1:" + port);

        assertNoSecrets(everythingLogged(e));
    }

    @Test
    void connectionDroppedDoesNotLeakCredentials() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // HttpURLConnection retries a dropped POST once, so keep accepting until the socket is closed
            final Thread t = new Thread(() -> {
                try {
                    while (true) {
                        try (Socket c = s.accept()) {
                            c.setSoLinger(true, 0);
                            c.getInputStream().read(new byte[16]);
                        }
                    }
                } catch (final IOException ignored) {
                    // the server socket was closed
                }
            });
            t.setDaemon(true);
            t.start();

            final SalesforceDataStoreException e = connectionFailure("http://127.0.0.1:" + s.getLocalPort());

            assertNoSecrets(everythingLogged(e));
        }
    }

    @Test
    void unauthorizedDoesNotLeakCredentials() {
        responseStatus = 401;
        responseBody = "{\"error\":\"invalid_grant\",\"error_description\":\"authentication failure\"}";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertNoSecrets(everythingLogged(e));
    }

    // ---- the cause of a failed token request is in the message ----

    @Test
    void unauthorizedReportsStatusAndErrorCode() {
        responseStatus = 401;
        responseBody = "{\"error\":\"invalid_grant\",\"error_description\":\"authentication failure\"}";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("401"), e.getMessage());
        assertTrue(e.getMessage().contains("invalid_grant"), e.getMessage());
        assertFalse(e.getMessage().contains("authentication failure"), "response text must not be echoed: " + e.getMessage());
    }

    @Test
    void tooManyRequestsReportsStatus() {
        responseStatus = 429;
        responseContentType = "text/plain";
        responseBody = "slow down, <secret-detail>";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("429"), e.getMessage());
        assertFalse(e.getMessage().contains("secret-detail"), e.getMessage());
    }

    @Test
    void serverErrorReportsStatus() {
        responseStatus = 500;
        responseContentType = "text/html";
        responseBody = "<html><body>Internal <b>failure</b> detail</body></html>";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("500"), e.getMessage());
        assertFalse(e.getMessage().contains("failure"), e.getMessage());
    }

    @Test
    void oddErrorCodeIsNotEchoed() {
        responseStatus = 400;
        responseBody = "{\"error\":\"some free text with spaces and <tags>\"}";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("400"), e.getMessage());
        assertFalse(e.getMessage().contains("free text"), e.getMessage());
    }

    // ---- auth_type is required ----

    @Test
    void missingAuthTypeIsReportedAsRequiredParameter() {
        final DataStoreParams params = params(baseUrl(), null);

        final SalesforceDataStoreException e = assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params));

        assertTrue(e.getMessage().contains("auth_type"), e.getMessage());
        assertTrue(e.getMessage().contains("required"), e.getMessage());
    }

    @Test
    void unknownAuthTypeIsStillInvalid() {
        final DataStoreParams params = params(baseUrl(), "token");

        final SalesforceDataStoreException e = assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params));

        assertTrue(e.getMessage().contains("auth_type"), e.getMessage());
        assertTrue(e.getMessage().contains("invalid"), e.getMessage());
    }

    // ---- a token response without the connection data is reported, not used ----

    @Test
    void passwordFlowReportsResponseWithoutAccessTokenAndInstanceUrl() {
        responseBody = "{}";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("access_token"), e.getMessage());
        assertTrue(e.getMessage().contains("instance_url"), e.getMessage());
        assertTrue(e.getMessage().contains("base_url"), e.getMessage());
        assertFalse(stackTrace(e).contains("null/services"), stackTrace(e));
        assertNoSecrets(everythingLogged(e));
    }

    @Test
    void responseWithoutInstanceUrlDoesNotEchoTheAccessToken() {
        responseBody = "{\"access_token\":\"IssuedTokenValue5\",\"id\":\"i\"}";

        final SalesforceDataStoreException e = connectionFailure(baseUrl());

        assertTrue(e.getMessage().contains("instance_url"), e.getMessage());
        assertFalse(e.getMessage().contains("access_token"), e.getMessage());
        assertFalse(stackTrace(e).contains("IssuedTokenValue5"), stackTrace(e));
    }

    @Test
    void tokenFlowReportsResponseWithoutInstanceUrl() throws Exception {
        responseBody = "{\"access_token\":\"IssuedTokenValue5\"}";

        final SalesforceDataStoreException e =
                assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(tokenParams(baseUrl())));

        assertTrue(e.getMessage().contains("instance_url"), e.getMessage());
        assertFalse(stackTrace(e).contains("IssuedTokenValue5"), stackTrace(e));
    }

    @Test
    void tokenFlowKeepsErrorAndDescription() throws Exception {
        responseStatus = 400;
        responseBody = "{\"error\":\"invalid_grant\",\"error_description\":\"user hasn't approved this consumer\"}";

        final SalesforceDataStoreException e =
                assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(tokenParams(baseUrl())));

        assertTrue(e.getMessage().contains("invalid_grant"), e.getMessage());
        assertTrue(e.getMessage().contains("approved this consumer"), e.getMessage());
    }

    @Test
    void tokenFlowReportsStatusOfUnreadableResponse() throws Exception {
        responseStatus = 503;
        responseContentType = "text/html";
        responseBody = "<html>unavailable</html>";

        final SalesforceDataStoreException e =
                assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(tokenParams(baseUrl())));

        assertTrue(stackTrace(e).contains("HTTP status: 503"), stackTrace(e));
    }

    // ---- timeouts ----

    @Test
    void silentTokenEndpointEndsWithReadTimeout() throws IOException {
        // the connection is accepted by the backlog but nothing is ever answered
        try (ServerSocket s = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            final DataStoreParams params = passwordParams("http://127.0.0.1:" + s.getLocalPort());
            params.put("read_timeout", "500");

            final SalesforceDataStoreException e = assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params)));

            assertTrue(stackTrace(e).contains("SocketTimeoutException: Read timed out"), stackTrace(e));
            assertNoSecrets(everythingLogged(e));
        }
    }

    @Test
    void silentTokenEndpointEndsWithReadTimeoutInTokenFlow() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            final DataStoreParams params = tokenParams("http://127.0.0.1:" + s.getLocalPort());
            params.put("read_timeout", "500");

            final SalesforceDataStoreException e = assertTimeoutPreemptively(Duration.ofSeconds(20),
                    () -> assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params)));

            assertTrue(stackTrace(e).contains("SocketTimeoutException: Read timed out"), stackTrace(e));
        }
    }

    @Test
    void silentBulkEndpointEndsWithReadTimeout() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            responseBody = "{\"access_token\":\"tok\",\"instance_url\":\"http://127.0.0.1:" + s.getLocalPort() + "\",\"id\":\"i\"}";
            final DataStoreParams params = passwordParams(baseUrl());
            params.put("read_timeout", "500");
            final ConnectionProvider provider = new ConnectionProvider(params);

            final SalesforceDataStoreException e =
                    assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertThrows(SalesforceDataStoreException.class,
                            () -> BulkUtil.createJob(provider.getBulkConnection(), "Account")));

            assertTrue(stackTrace(e).contains("Read timed out"), stackTrace(e));
        }
    }

    @Test
    void defaultTimeoutsApplyToSoapAndBulkConnections() {
        responseBody = "{\"access_token\":\"tok\",\"instance_url\":\"https://x.example.com\",\"id\":\"i\"}";

        final ConnectionProvider provider = new ConnectionProvider(passwordParams(baseUrl()));

        assertEquals(20000, provider.getPartnerConnection().getConfig().getConnectionTimeout());
        // no read timeout unless set: a timed out request would drop documents that a slow one returns
        assertEquals(0, provider.getPartnerConnection().getConfig().getReadTimeout());
        assertEquals(20000, provider.getBulkConnection().getConfig().getConnectionTimeout());
        assertEquals(0, provider.getBulkConnection().getConfig().getReadTimeout());
        final CurlRequest request = provider.createTokenRequest("grant_type", "password");
        assertEquals(20000, timeoutOf(request, "connectTimeout"));
        assertEquals(0, timeoutOf(request, "readTimeout"));
    }

    @Test
    void timeoutParametersAreApplied() {
        responseBody = "{\"access_token\":\"tok\",\"instance_url\":\"https://x.example.com\",\"id\":\"i\"}";
        final DataStoreParams params = passwordParams(baseUrl());
        params.put("connection_timeout", "1234");
        params.put("read_timeout", "5678");

        final ConnectionProvider provider = new ConnectionProvider(params);

        assertEquals(1234, provider.getBulkConnection().getConfig().getConnectionTimeout());
        assertEquals(5678, provider.getBulkConnection().getConfig().getReadTimeout());
        assertEquals(5678, timeoutOf(provider.createTokenRequest("grant_type", "password"), "readTimeout"));
    }

    @Test
    void invalidTimeoutParameterIsReported() {
        for (final String value : new String[] { "10s", "-1" }) {
            final DataStoreParams params = passwordParams(baseUrl());
            params.put("read_timeout", value);

            final SalesforceDataStoreException e = assertThrows(SalesforceDataStoreException.class, () -> new ConnectionProvider(params));

            assertTrue(e.getMessage().contains("read_timeout"), e.getMessage());
        }
    }

    private DataStoreParams tokenParams(final String baseUrl) throws Exception {
        final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        final DataStoreParams params = params(baseUrl, "oauth_token");
        params.put("private_key", Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded()));
        return params;
    }

    private static int timeoutOf(final CurlRequest request, final String name) {
        try {
            final Field field = CurlRequest.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(request);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
