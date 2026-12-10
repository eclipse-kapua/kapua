/*******************************************************************************
 * Copyright (c) 2017, 2026 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Eurotech - initial API and implementation
 *     Red Hat Inc
 *******************************************************************************/
package org.eclipse.kapua.service.storeengine.client.rest;

import com.google.common.base.Strings;
import com.google.inject.Inject;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.nio.client.HttpAsyncClientBuilder;
import org.apache.http.impl.nio.conn.PoolingNHttpClientConnectionManager;
import org.apache.http.impl.nio.reactor.DefaultConnectingIOReactor;
import org.apache.http.nio.conn.NoopIOSessionStrategy;
import org.apache.http.nio.conn.SchemeIOSessionStrategy;
import org.apache.http.nio.conn.ssl.SSLIOSessionStrategy;
import org.apache.http.impl.nio.reactor.IOReactorConfig;
import org.apache.http.nio.reactor.IOReactorException;
import org.apache.http.nio.reactor.IOReactorExceptionHandler;
import org.apache.http.ssl.SSLContextBuilder;
import org.apache.http.ssl.SSLContexts;
import org.apache.http.ssl.TrustStrategy;
import org.eclipse.kapua.commons.localevent.ExecutorWrapper;
import org.eclipse.kapua.commons.util.log.ConfigurationPrinter;
import org.eclipse.kapua.service.storeengine.client.StoreEngineClientProvider;
import org.eclipse.kapua.service.storeengine.client.ModelContext;
import org.eclipse.kapua.service.storeengine.client.QueryConverter;
import org.eclipse.kapua.service.storeengine.client.configuration.StoreEngineClientConfiguration;
import org.eclipse.kapua.service.storeengine.client.configuration.StoreEngineClientSslConfiguration;
import org.eclipse.kapua.service.storeengine.client.configuration.StoreEngineNode;
import org.eclipse.kapua.service.storeengine.client.exception.ClientInitializationException;
import org.eclipse.kapua.service.storeengine.client.exception.ClientProviderInitException;
import org.eclipse.kapua.service.storeengine.client.exception.ClientUnavailableException;
import org.eclipse.kapua.service.storeengine.client.rest.lowlevel.StoreEngineClient;
import org.eclipse.kapua.service.storeengine.client.rest.lowlevel.StoreEngineClientBuilder;
import org.eclipse.kapua.service.storeengine.client.utils.InetAddressParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * {@link StoreEngineClientProvider} REST implementation.
 * <p>
 * Instantiates, in a Singleton fashion, and manages the {@link RestStoreEngineClientWrapper}.
 *
 * @since 1.0.0
 */
public class RestStoreEngineClientProvider implements StoreEngineClientProvider<RestStoreEngineClientWrapper> {

    static final Logger LOG = LoggerFactory.getLogger(RestStoreEngineClientProvider.class);

    private static final String PROVIDER_CANNOT_CLOSE_CLIENT_MSG = "Cannot close ElasticSearch REST client. Client is already closed or not initialized";

    private static final int TASK_INITIAL_DELAY = 10;
    private static final int TASK_MAX_ONGOING_OPERATION = 100;
    private static BlockingQueue<String> clientWrapperReloadEventQueue = new LinkedBlockingDeque<>(TASK_MAX_ONGOING_OPERATION);
    private static final int TASK_SYNC_TIMEOUT = 30;
    private ExecutorWrapper executorWrapper;
    private volatile boolean running;

    private CopyOnWriteArrayList<RestStoreEngineClientWrapper> restStoreEngineClientWrappers;

    private final StoreEngineClientConfiguration storeEngineClientConf;
    private final ModelContext modelContext;
    private final QueryConverter modelConverter;
    private final MetricsEsClient metrics;
    private final StoreEngineClientBuilder storeEngineClientBuilder;
    private int poolSize;//between init and close the size is always fix so lets keep it in an instance variable
    private volatile boolean initialized;
    private volatile boolean closed = true;

    @Inject
    public RestStoreEngineClientProvider(
            StoreEngineClientBuilder storeEngineClientBuilder,
            StoreEngineClientConfiguration storeEngineClientConf,
            ModelContext modelContext,
            QueryConverter modelConverter,
            MetricsEsClient metricsEsClient) {
        this.metrics = metricsEsClient;
        this.storeEngineClientBuilder = storeEngineClientBuilder;
        this.storeEngineClientConf = storeEngineClientConf;
        this.modelContext = modelContext;
        this.modelConverter = modelConverter;
    }

    @Override
    public RestStoreEngineClientProvider init() throws ClientProviderInitException {
        if (!closed) {
            LOG.warn(storeEngineClientBuilder.getVendorName() + " rest client provider: closing the pool failed at a previous stage, trying to close before init.");
            close();
        }
        if (initialized && closed) {
            return this;
        }
        synchronized (RestStoreEngineClientProvider.class) {
            if (!closed) {
                throw new ClientProviderInitException("Client pool not closed");
            }
            if (initialized) { //this check is needed, in addition to the same above, to avoid multiple initializations with multi-threading
                return this;
            }
            if (storeEngineClientConf == null) {
                throw new ClientProviderInitException("Client configuration not defined");
            }
            if (modelContext == null) {
                throw new ClientProviderInitException("Model context not defined");
            }
            if (modelConverter == null) {
                throw new ClientProviderInitException("Model converter not defined");
            }

            // Print Configurations
            ConfigurationPrinter configurationPrinter =
                    ConfigurationPrinter
                            .create()
                            .withLogger(LOG)
                            .withLogLevel(ConfigurationPrinter.LogLevel.INFO)
                            .withTitle(storeEngineClientBuilder.getVendorName() + " REST Provider Configuration")
                            .addParameter("Module Name", storeEngineClientConf.getModuleName())
                            .addParameter("Cluster Name", storeEngineClientConf.getClusterName());

            try {
                configurationPrinter.openSection("Nodes");

                int nodesIndex = 1;
                for (StoreEngineNode node : storeEngineClientConf.getNodes()) {
                    configurationPrinter
                            .openSection("# " + nodesIndex++)
                            .addParameter("Host", node.getAddress())
                            .addParameter("Port", node.getPort())
                            .closeSection();
                }
            } finally {
                configurationPrinter.closeSection();
            }

            // SSL Configuration
            try {
                configurationPrinter
                        .openSection("SSL Layer")
                        .addParameter("Is Enabled", storeEngineClientConf.getSslConfiguration().isEnabled());

                if (storeEngineClientConf.getSslConfiguration().isEnabled()) {
                    configurationPrinter
                            .addParameter("Key Store Path", storeEngineClientConf.getSslConfiguration().getKeyStorePath())
                            .addParameter("Key Store Type", storeEngineClientConf.getSslConfiguration().getKeyStoreType())
                            .addParameter("Key Store Password", Strings.isNullOrEmpty(storeEngineClientConf.getSslConfiguration().getKeyStorePassword()) ? "No" : "Yes")
                            .addParameter("Trust Store Path", storeEngineClientConf.getSslConfiguration().getTrustStorePath())
                            .addParameter("Trust Store Password", Strings.isNullOrEmpty(storeEngineClientConf.getSslConfiguration().getTrustStorePassword()) ? "No" : "Yes");
                }

            } finally {
                configurationPrinter.closeSection();
            }

            // Other configurations
            configurationPrinter
                    .addParameter("Model Context", modelContext)
                    .addParameter("Model Converter", modelConverter)
                    .printLog();

            // Init Kapua Elasticsearch Client
            try {
                int poolSize = storeEngineClientConf.getPoolSize();
                if (poolSize >= 1) {
                    LOG.info("ES Rest Client - Configured pool of size {}", poolSize);
                } else {
                    LOG.warn("ES Rest Client - Configured pool of size {} is invalid, set to default 1", poolSize);
                    poolSize = 1;
                }
                initClientPool(poolSize);
            } catch (Exception e) {
                try {
                    closeClientPool();
                } catch (IOException ioExc) {
                    LOG.warn(PROVIDER_CANNOT_CLOSE_CLIENT_MSG, ioExc);
                }
                throw new ClientProviderInitException(e, "Cannot init StoreEngineClientWrapper");
            }
            LOG.info("Initializing RestStoreEngineClientWrapper rebuilder...");
            running = true;
            executorWrapper = new ExecutorWrapper(RestStoreEngineClientProvider.class.getSimpleName(), () -> {
                while (running) {
                    try {
                        String wrapperId = clientWrapperReloadEventQueue.poll(TASK_SYNC_TIMEOUT, TimeUnit.MILLISECONDS);
                        if (wrapperId != null) {
                            restartWrapper(wrapperId);
                        }
                    } catch (InterruptedException e) {
                        //do nothing...
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Exception e) {
                        //do nothing
                        LOG.error("Error while restarting ES client wrapper: {}", e.getMessage(), e);
                    }
                }
            }, TASK_INITIAL_DELAY, TimeUnit.SECONDS);
            executorWrapper.start();
            LOG.info("Initializing RestStoreEngineClientWrapper rebuilder... DONE");
            return this;
        }
    }

    /**
     * Closes the {@link RestStoreEngineClientProvider}.
     * <p>
     * It takes care of closing the {@link StoreEngineClient}.
     *
     * @since 1.0.0
     */
    @Override
    public void close() {
        synchronized (RestStoreEngineClientProvider.class) {
            try {
                running = false;
                if (executorWrapper != null) {
                    executorWrapper.stop();
                    executorWrapper = null;
                }
                LOG.info("ES Rest Client - Closing pool");
                closeClientPool();
            } catch (IOException e) {
                LOG.warn(PROVIDER_CANNOT_CLOSE_CLIENT_MSG, e);
            }
        }
    }

    /**
     * Closes the {@link StoreEngineClient} pool.
     * <p>
     *
     * @throws IOException
     *         see {@link StoreEngineClient#close()} javadoc.
     * @since 2.0.0
     */
    private void closeClientPool() throws IOException {
        initialized = false;
        if (restStoreEngineClientWrappers == null) {
            closed = true;
            return;
        }
        closed = false;
        for (int i = 0; i < restStoreEngineClientWrappers.size(); i++) {
            if (restStoreEngineClientWrappers.get(i) != null) {
                restStoreEngineClientWrappers.get(i).close();
                restStoreEngineClientWrappers.set(i, null);
            }
        }
        restStoreEngineClientWrappers.clear();
        restStoreEngineClientWrappers = null;
        closed = true;
    }

    /**
     * Initializes the {@link StoreEngineClient} pool as per {@link StoreEngineClientConfiguration}.
     *
     * @return The initialized {@link StoreEngineClient} pool.
     * @throws ClientInitializationException
     *         if any {@link Exception} occurs while {@link StoreEngineClient} initialization.
     * @since 2.0.0
     */
    private void initClientPool(int poolSize) throws ClientInitializationException {
        initialized = false;
        RestStoreEngineClientWrapper[] clientPoolItems = new RestStoreEngineClientWrapper[poolSize];
        for (int i = 0; i < poolSize; i++) {
            clientPoolItems[i] = createClientWrapper(UUID.randomUUID().toString());
            clientPoolItems[i].init();
        }
        restStoreEngineClientWrappers = new CopyOnWriteArrayList<>(clientPoolItems);
        initialized = true;
    }

    private void restartWrapper(String wrapperId) throws ClientInitializationException {
        synchronized (RestStoreEngineClientProvider.class) {
            OptionalInt position = IntStream.range(0, poolSize)
                    .filter(i -> wrapperId.equals(restStoreEngineClientWrappers.get(i).getId()))
                    .findFirst();
            if (position.isPresent()) {
                RestStoreEngineClientWrapper oldInstance = restStoreEngineClientWrappers.get(position.getAsInt());
                if (!running || restStoreEngineClientWrappers == null) {
                    return;
                }
                //creates a new one
                String newId = UUID.randomUUID().toString();
                RestStoreEngineClientWrapper newInstance = createClientWrapper(newId);
                newInstance.init();
                restStoreEngineClientWrappers.set(position.getAsInt(), newInstance);
                LOG.info("Restored RestStoreEngineClientWrapper on position {} [oldId: {} - new id: {}]", position.getAsInt(), wrapperId, newId);
                //close the old one no more referenced by the list
                oldInstance.close();
            }
            else {
                LOG.debug("Cannot restart the RestStoreEngineClientWrapper with id {}. Wrapper not found (removed by another task may be?)", wrapperId);
            }
        }
    }

    private RestStoreEngineClientWrapper createClientWrapper(String wrapperId) throws ClientInitializationException {
        if (storeEngineClientConf.getNodes().isEmpty()) {
            throw new ClientInitializationException("No Elasticsearch nodes are configured");
        }

        boolean sslEnabled = storeEngineClientConf.getSslConfiguration().isEnabled();
        LOG.info("ES Rest Client - SSL Layer: {}", (sslEnabled ? "Enabled" : "Disabled "));
        List<HttpHost> hosts;
        try {
            hosts = InetAddressParser
                    .parseAddresses(storeEngineClientConf.getNodes())
                    .stream()
                    .peek(inetSocketAddress -> LOG.info("Evaluating address: {}", inetSocketAddress))
                    .filter(inetSocketAddress -> {
                        if (inetSocketAddress == null) {
                            LOG.warn("Null Inet Socket Address! Skipping...");
                            return false;
                        }
                        return true;
                    }).filter(inetSocketAddress -> {
                        if (inetSocketAddress.getAddress() == null) {
                            LOG.warn("Invalid Inet Socket Address! Skipping...");
                            return false;
                        }
                        return true;
                    }).filter(inetSocketAddress -> {
                        if (inetSocketAddress.getHostName() == null) {
                            LOG.warn("Invalid Inet Socket hostname! Skipping...");
                            return false;
                        }
                        return true;
                    })
                    .map(inetSocketAddress -> {
                                LOG.info("Inet Socket Address: {}", inetSocketAddress);
                                return new HttpHost(
                                        inetSocketAddress.getAddress(),
                                        inetSocketAddress.getHostName(),
                                        inetSocketAddress.getPort(),
                                        (sslEnabled ? "https" : "http"));
                            }
                    )
                    .collect(Collectors.toList());
        } catch (Exception e) {
            throw new ClientInitializationException(e, "Error while parsing node addresses!");
        }

        StoreEngineClientBuilder restClientBuilder = storeEngineClientBuilder.initializeAndSetHosts(hosts.toArray(new HttpHost[0]));
        SSLContext sslContext = null;
        if (sslEnabled) {
            try {
                SSLContextBuilder sslBuilder = SSLContexts.custom();
                initKeyStore(sslBuilder);
                initTrustStore(sslBuilder);

                sslContext = sslBuilder.build();
            } catch (NoSuchAlgorithmException | KeyManagementException e) {
                throw new ClientInitializationException(e, "Failed to build SSLContext");
            }
        }

        String username = storeEngineClientConf.getUsername();
        String password = storeEngineClientConf.getPassword();
        CredentialsProvider credentialsProvider = null;
        if (StringUtils.isNotBlank(username) && StringUtils.isNotBlank(password)) {
            credentialsProvider = new BasicCredentialsProvider();
            credentialsProvider.setCredentials(AuthScope.ANY, new UsernamePasswordCredentials(username, password));
        }

        //issue #
        final SSLContext finalSslContext = sslContext;
        final CredentialsProvider finalCredentialsProvider = credentialsProvider;
        AtomicReference<DefaultConnectingIOReactor> reactorRef = new AtomicReference<>();
        restClientBuilder.setHttpClientConfigCallback(httpClientBuilder -> customizeHttpClient(httpClientBuilder, finalSslContext, finalCredentialsProvider, reactorRef));
        //        restClientBuilder.setFailureListener(new RestElasticsearchFailureListener());
        restClientBuilder.setRequestConfigCallback(
                requestConfigBuilder -> {
                    storeEngineClientConf.getRequestConfiguration().getConnectionTimeoutMillis().ifPresent(timout -> requestConfigBuilder.setConnectTimeout(timout));
                    storeEngineClientConf.getRequestConfiguration().getSocketTimeoutMillis().ifPresent(timout -> requestConfigBuilder.setSocketTimeout(timout));
                    return requestConfigBuilder;
                });
        // Create Client Wrapper
        RestStoreEngineClientWrapper wrapper = new RestStoreEngineClientWrapper(
                wrapperId,
                clientWrapperReloadEventQueue,
                restClientBuilder.build(),
                reactorRef.get(),
                modelContext,
                modelConverter,
                storeEngineClientConf,
                metrics);

        return wrapper;
    }

    private HttpAsyncClientBuilder customizeHttpClient(HttpAsyncClientBuilder httpClientBuilder, SSLContext sslContext, CredentialsProvider credentialsProvider, AtomicReference<DefaultConnectingIOReactor> reactorRef) {
        try {
            if (credentialsProvider != null) {
                httpClientBuilder.setDefaultCredentialsProvider(credentialsProvider);
            }

            PoolingNHttpClientConnectionManager poolConnManager;
            DefaultConnectingIOReactor ioReactor = getDefaultConnectingIOReactor();
            reactorRef.set(ioReactor);
            if (sslContext != null) {
                //we need to set SSL context inside the connectionManager because it hides SSL settings that are set directly to the builder
                SSLIOSessionStrategy s = new SSLIOSessionStrategy(sslContext);
                RegistryBuilder<SchemeIOSessionStrategy> rb = RegistryBuilder.create();
                rb.register("https", s).register("http", NoopIOSessionStrategy.INSTANCE);
                poolConnManager = new PoolingNHttpClientConnectionManager(ioReactor, rb.build());
            } else {
                poolConnManager = new PoolingNHttpClientConnectionManager(ioReactor);
            }
            storeEngineClientConf.getConnectionConfiguration().getMaxTotal().ifPresent(val -> poolConnManager.setMaxTotal(val));
            storeEngineClientConf.getConnectionConfiguration().getDefaultMaxPerRoute().ifPresent(val -> poolConnManager.setDefaultMaxPerRoute(val));
            httpClientBuilder.setConnectionManager(poolConnManager);
            LOG.info("ES Rest Client - Client connection manager maxTotal: {}, defaultMaxPerRoute: {}", poolConnManager.getMaxTotal(), poolConnManager.getDefaultMaxPerRoute());
        } catch (IOReactorException e) {
            throw new RuntimeException(e);
        }

        return httpClientBuilder;
    }

    @Override
    public RestStoreEngineClientWrapper getStoreEngineClient() throws ClientUnavailableException, ClientProviderInitException {
        this.init();
        // To evenly distribute requests among clients, calculate the index to return in a round robin style.
        int clientIndex = Math.abs(nextClientIndex.getAndAdd(1) % restStoreEngineClientWrappers.size());
        LOG.debug("Elasticsearch client provider pool get ES client: assign index {} in a pool of {}", clientIndex, restStoreEngineClientWrappers.size());
        RestStoreEngineClientWrapper clientWrapper = restStoreEngineClientWrappers.get(clientIndex);
        return clientWrapper;
    }
    // Private methods

    /**
     * Gets the {@link DefaultConnectingIOReactor}.
     * This thing is motivated by this https://github.com/eclipse/kapua/pull/3564 (specifically, this issue: https://github.com/elastic/elasticsearch/issues/49124)
     * Maybe in the future, with future ES versions, the problem will be fixed and this won't be needed anymore
     * @return The {@link DefaultConnectingIOReactor}.
     * @since 1.3.0
     */
    private DefaultConnectingIOReactor getDefaultConnectingIOReactor() throws IOReactorException {
        final DefaultConnectingIOReactor ioReactor;
        final Optional<Integer> numberOfIOThreads = storeEngineClientConf.getConnectionConfiguration().getNumberOfIOThreads();
        if (numberOfIOThreads.isPresent()) {
            ioReactor = new DefaultConnectingIOReactor(
                    IOReactorConfig.custom().setIoThreadCount(
                            numberOfIOThreads.get()
                    ).build()
            );
            LOG.info("ES Rest Client - DefaultConnectingIOReactor thread count to: {}", numberOfIOThreads.get());
        } else {
            ioReactor = new DefaultConnectingIOReactor();
        }
        ioReactor.setExceptionHandler(new IOReactorExceptionHandler() {

            @Override
            public boolean handle(IOException e) {
                metrics.getException().inc();
                LOG.warn("IOReactor encountered a checked exception: {}", e.getMessage(), e);
                //return true to note this exception as handled, it will not be re-thrown
                return true;
            }

            @Override
            public boolean handle(RuntimeException e) {
                metrics.getRuntimeException().inc();
                LOG.warn("IOReactor encountered a runtime exception: {}", e.getMessage(), e);
                //return true to note this exception as handled, it will not be re-thrown
                return true;
            }
        });
        return ioReactor;
    }

    /**
     * Initializes the {@link KeyStore}  as per  {@link StoreEngineClientSslConfiguration} with the given {@link SSLContextBuilder}.
     *
     * @param sslBuilder
     *         The {@link SSLContextBuilder} to use.
     * @throws ClientInitializationException
     *         if {@link KeyStore} cannot be initialized.
     * @since 1.0.0
     */
    private void initKeyStore(SSLContextBuilder sslBuilder) throws ClientInitializationException {
        String keystorePath = storeEngineClientConf.getSslConfiguration().getKeyStorePath();
        String keystorePassword = storeEngineClientConf.getSslConfiguration().getKeyStorePassword();
        LOG.info("ES Rest Client - Keystore path: {}", StringUtils.isNotBlank(keystorePath) ? keystorePath : "None");

        if (StringUtils.isNotBlank(keystorePath)) {
            try {
                sslBuilder.loadKeyMaterial(loadKeyStore(keystorePath, keystorePassword), null);
            } catch (UnrecoverableKeyException | NoSuchAlgorithmException | KeyStoreException lkme) {
                throw new ClientInitializationException(lkme, "Failed to init KeyStore");
            }
        }
    }

    /**
     * Initializes the {@link TrustStrategy} as per {@link StoreEngineClientSslConfiguration} with the given {@link SSLContextBuilder}
     * <p>
     * Truststore 2 available configurations:
     * <ol>
     *     <li>Set the custom trust manager: if {@link StoreEngineClientSslConfiguration#getTrustStorePath()} is defined</li>
     *     <li>Use the JVM default truststore: as fallback option</li>
     * </ol>
     *
     * @param sslBuilder 
     *          The {@link SSLContextBuilder} to use.
     * @throws ClientInitializationException 
     *          if {@link KeyStore} cannot be initialized.
     * @since 1.0.0
     */
    private void initTrustStore(SSLContextBuilder sslBuilder) throws ClientInitializationException {
        String truststorePath = storeEngineClientConf.getSslConfiguration().getTrustStorePath();
        String truststorePassword = storeEngineClientConf.getSslConfiguration().getTrustStorePassword();
        LOG.info("ES Rest Client - Truststore path: {}", StringUtils.isNotBlank(truststorePath) ? truststorePath : "None");

        try {
            if (StringUtils.isNotBlank(truststorePath)) {
                sslBuilder.loadTrustMaterial(loadKeyStore(truststorePath, truststorePassword), null);
            } else {
                sslBuilder.loadTrustMaterial((TrustStrategy) null); //This will load JVM default truststore (with common root certificates in it). Useful for usual production deployment
            }
        } catch (NoSuchAlgorithmException | KeyStoreException ltme) {
            throw new ClientInitializationException(ltme, "Failed to init TrustStore");
        }
    }

    /**
     * Loads the {@link KeyStore}  as per {@link StoreEngineClientSslConfiguration}.
     *
     * @param keystorePath
     *         The {@link KeyStore} path.
     * @param keystorePassword
     *         The {@link KeyStore} password.
     * @return The initialized {@link KeyStore}.
     * @throws ClientInitializationException
     *         if {@link KeyStore} cannot be loaded.
     * @since 1.0.0
     */
    private KeyStore loadKeyStore(String keystorePath, String keystorePassword) throws ClientInitializationException {
        try (InputStream is = Files.newInputStream(new File(keystorePath).toPath())) {
            KeyStore keystore = KeyStore.getInstance(storeEngineClientConf.getSslConfiguration().getKeyStoreType());
            keystore.load(is, keystorePassword.toCharArray());
            return keystore;
        } catch (IOException | KeyStoreException | CertificateException | NoSuchAlgorithmException e) {
            throw new ClientInitializationException(e, "Failed to load KeyStore");
        }
    }
}
