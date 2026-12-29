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

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.codelibs.core.exception.InterruptedRuntimeException;
import org.codelibs.fess.app.service.FailureUrlService;
import org.codelibs.fess.crawler.filter.UrlFilter;
import org.codelibs.fess.ds.callback.IndexUpdateCallback;
import org.codelibs.fess.ds.salesforce.api.sobject.StandardObject;
import org.codelibs.fess.entity.DataStoreParams;
import org.codelibs.fess.exception.DataStoreException;
import org.codelibs.fess.helper.CrawlerStatsHelper;
import org.codelibs.fess.helper.SystemHelper;
import org.codelibs.fess.opensearch.config.exentity.CrawlingConfig;
import org.codelibs.fess.opensearch.config.exentity.DataConfig;
import org.codelibs.fess.opensearch.config.exentity.FailureUrl;
import org.codelibs.fess.util.ComponentUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.objenesis.ObjenesisStd;

import com.sforce.async.AsyncApiException;
import com.sforce.async.AsyncExceptionCode;
import com.sforce.async.BatchInfo;
import com.sforce.async.BatchStateEnum;
import com.sforce.async.BulkConnection;
import com.sforce.async.ContentType;
import com.sforce.async.JobInfo;
import com.sforce.async.QueryResultList;
import com.sforce.ws.ConnectorConfig;

/**
 * An object that cannot be read must cost that object only, and must still make the crawl fail so that
 * Fess keeps the documents of the previous crawls. The whole data store runs against a fake Bulk API.
 */
public class SalesforceDataStorePartialFailureTest extends UnitDsTestCase {

    private final List<String> failureUrls = new ArrayList<>();

    private final List<String> indexed = new CopyOnWriteArrayList<>();

    /** Replaces the thread pool of the data store when set. */
    private ExecutorService pool;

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
    public void test_storeData_unreadableObjects_othersAreIndexedAndTheCrawlFails() throws Exception {
        final FakeBulkConnection bulk = new FakeBulkConnection();
        bulk.failedBatch = "Account";
        bulk.unreachableBatch = "Case";
        bulk.brokenResult = "Contact";

        assertThrows(DataStoreException.class, () -> crawl(bulk, new DataStoreParams()));

        final List<String> expected = Stream
                .concat(Stream.of(StandardObject.values()).map(so -> SalesforceClient.convertSnakeToCamel(so.name())),
                        Stream.of("Custom__c"))
                .filter(name -> !List.of("Account", "Case", "Contact").contains(name))
                .collect(Collectors.toList());
        assertEquals(expected, indexed);
        assertEquals(List.of("SalesforceDataStore:Case", "SalesforceDataStore:Account", "SalesforceDataStore:Contact"), failureUrls);
    }

    @Test
    public void test_storeData_failedBatchWithoutIgnoreError_stopsAtOnce() throws Exception {
        final FakeBulkConnection bulk = new FakeBulkConnection();
        bulk.failedBatch = SalesforceClient.convertSnakeToCamel(StandardObject.values()[0].name());
        final DataStoreParams paramMap = new DataStoreParams();
        paramMap.put("ignore_error", "false");

        assertThrows(DataStoreException.class, () -> crawl(bulk, paramMap));

        assertEquals(List.of(), indexed);
    }

    @Test
    public void test_storeData_stop_startsNoMoreObjects() throws Exception {
        final FakeBulkConnection bulk = new FakeBulkConnection();
        bulk.stopOnResult = true;

        crawl(bulk, new DataStoreParams());

        assertEquals(List.of(SalesforceClient.convertSnakeToCamel(StandardObject.values()[0].name())), bulk.createdJobs);
        assertEquals("the records read after the stop must not be indexed", List.of(), indexed);
    }

    @Test
    public void test_storeData_slowRecord_theCrawlWaitsForIt() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger waits = new AtomicInteger();
        pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(1),
                new ThreadPoolExecutor.CallerRunsPolicy()) {
            @Override
            protected void beforeExecute(final Thread thread, final Runnable task) {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    thread.interrupt();
                }
            }

            @Override
            public boolean awaitTermination(final long timeout, final TimeUnit unit) throws InterruptedException {
                // the first wait expires while the record is still being processed
                if (waits.incrementAndGet() == 1) {
                    return false;
                }
                release.countDown();
                return super.awaitTermination(timeout, unit);
            }
        };

        crawl(new FakeBulkConnection(), new DataStoreParams());

        assertEquals(2, waits.get());
        assertEquals(StandardObject.values().length + 1, indexed.size());
    }

    @Test
    public void test_storeData_interruptedWhileWaiting_theCrawlFails() throws Exception {
        final AtomicBoolean cancelled = new AtomicBoolean();
        pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(1),
                new ThreadPoolExecutor.CallerRunsPolicy()) {
            @Override
            public boolean awaitTermination(final long timeout, final TimeUnit unit) throws InterruptedException {
                throw new InterruptedException();
            }

            @Override
            public List<Runnable> shutdownNow() {
                cancelled.set(true);
                return super.shutdownNow();
            }
        };

        assertThrows(InterruptedRuntimeException.class, () -> crawl(new FakeBulkConnection(), new DataStoreParams()));

        assertTrue(cancelled.get());
        // shutdownNow does not wait, and a worker left running would report to the failure URL service of the next test
        final long deadline = System.currentTimeMillis() + 30000L;
        while (!pool.isTerminated() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        assertTrue(pool.isTerminated());
    }

    @Test
    public void test_storeData_notProcessedBatch_failsTheObject() throws Exception {
        final FakeBulkConnection bulk = new FakeBulkConnection();
        bulk.notProcessedBatch = "Account";

        // a batch which is polled forever must not hang the test run
        final Thread thread = new Thread(() -> {
            try {
                Thread.sleep(30000);
                bulk.notProcessedBatch = null;
            } catch (final InterruptedException e) {
                // the crawl ended
            }
        });
        thread.setDaemon(true);
        thread.start();
        try {
            assertThrows(DataStoreException.class, () -> crawl(bulk, new DataStoreParams()));
        } finally {
            thread.interrupt();
        }

        assertEquals(List.of("SalesforceDataStore:Account"), failureUrls);
    }

    private void crawl(final FakeBulkConnection bulk, final DataStoreParams paramMap) {
        paramMap.put("custom", "Custom__c");
        paramMap.put("Custom__c.title", "Name");
        paramMap.put("Custom__c.contents", "Name");
        final SalesforceDataStore store = new SalesforceDataStore() {
            @Override
            public String getName() {
                // the simple name of an anonymous class is empty
                return "SalesforceDataStore";
            }

            @Override
            protected SalesforceClient createClient(final DataStoreParams params) {
                return newClient(params, bulk);
            }

            @Override
            protected ExecutorService newFixedThreadPool(final int nThreads) {
                return pool != null ? pool : super.newFixedThreadPool(nThreads);
            }

            @Override
            protected UrlFilter getUrlFilter(final DataStoreParams params) {
                return null;
            }
        };
        bulk.stop = store::stop;
        store.storeData(new DataConfig(), new IndexUpdateCallback() {
            @Override
            public void store(final DataStoreParams params, final Map<String, Object> dataMap) {
                indexed.add((String) ((Map<?, ?>) dataMap.get("title")).get("type"));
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
        }, paramMap, Map.of("title", "object"), new HashMap<>());
    }

    private static SalesforceClient newClient(final DataStoreParams paramMap, final BulkConnection bulk) {
        // The constructors connect to Salesforce.
        final ObjenesisStd objenesis = new ObjenesisStd();
        final SalesforceClient.ConnectionProvider provider = objenesis.newInstance(SalesforceClient.ConnectionProvider.class);
        final SalesforceClient client = objenesis.newInstance(SalesforceClient.class);
        set(SalesforceClient.ConnectionProvider.class, provider, "bulkConnection", bulk);
        set(SalesforceClient.class, client, "connectionProvider", provider);
        set(SalesforceClient.class, client, "paramMap", paramMap);
        set(SalesforceClient.class, client, "instanceUrl", "https://example.my.salesforce.com");
        return client;
    }

    private static void set(final Class<?> clazz, final Object target, final String name, final Object value) {
        try {
            final Field field = clazz.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A Bulk API which returns one record per object; job, batch and result IDs are the object name. */
    private static class FakeBulkConnection extends BulkConnection {
        String failedBatch;
        String unreachableBatch;
        volatile String notProcessedBatch;
        String brokenResult;
        boolean stopOnResult;
        Runnable stop;
        final List<String> createdJobs = new ArrayList<>();

        private final Map<String, String> queries = new HashMap<>();

        FakeBulkConnection() throws AsyncApiException {
            super(config());
        }

        private static ConnectorConfig config() {
            final ConnectorConfig config = new ConnectorConfig();
            config.setSessionId("session");
            config.setRestEndpoint("https://example.my.salesforce.com/services/async/46.0");
            return config;
        }

        @Override
        public JobInfo createJob(final JobInfo job) {
            createdJobs.add(job.getObject());
            final JobInfo result = new JobInfo();
            result.setId(job.getObject());
            result.setObject(job.getObject());
            return result;
        }

        @Override
        public BatchInfo createBatchFromStream(final JobInfo job, final InputStream input) {
            try {
                queries.put(job.getId(), new String(input.readAllBytes(), StandardCharsets.UTF_8));
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
            final BatchInfo batch = new BatchInfo();
            batch.setId(job.getId());
            return batch;
        }

        @Override
        public BatchInfo getBatchInfo(final String jobId, final String batchId, final ContentType contentType) throws AsyncApiException {
            if (batchId.equals(unreachableBatch)) {
                throw new AsyncApiException("Read timed out", AsyncExceptionCode.ClientInputError);
            }
            final BatchInfo batch = new BatchInfo();
            batch.setId(batchId);
            if (batchId.equals(notProcessedBatch)) {
                batch.setState(BatchStateEnum.NotProcessed);
                return batch;
            }
            batch.setState(batchId.equals(failedBatch) ? BatchStateEnum.Failed : BatchStateEnum.Completed);
            return batch;
        }

        @Override
        public QueryResultList getQueryResultList(final String jobId, final String batchId, final ContentType contentType) {
            final QueryResultList list = new QueryResultList();
            list.setResult(new String[] { batchId });
            return list;
        }

        @Override
        public InputStream getQueryResultStream(final String jobId, final String batchId, final String resultId) {
            if (stopOnResult) {
                stop.run();
            }
            final String query = queries.get(jobId);
            final String record = Stream.of(query.substring("SELECT ".length(), query.indexOf(" FROM ")).split(","))
                    .distinct()
                    .map(field -> "\"" + field + "\":\"1\"")
                    .collect(Collectors.joining(",", "{", "}"));
            final String json = jobId.equals(brokenResult) ? "[{" : "[" + record + "]";
            return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public JobInfo closeJob(final String jobId) {
            return new JobInfo();
        }
    }
}
