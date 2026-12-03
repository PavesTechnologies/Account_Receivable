package com.AccountReceivableManagement.cdc.runner;

import com.AccountReceivableManagement.cdc.config.properties.ClientCdcProperties;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Vestigial: the Client CDC engine's lifecycle now lives in
 * {@code ClientCdcConfig.DebeziumEngineRunner} (a {@code SmartLifecycle} that can
 * rebuild the engine on restart), which is why the Project side has no runner class
 * at all. Everything below is commented out and this bean does nothing.
 *
 * <p>It must NOT inject {@code DebeziumEngine}: {@link ClientCdcConfig#debeziumEngine}
 * is deliberately not a {@code @Bean}, so no such bean exists and requiring one failed
 * startup outright whenever {@code client-cdc.enabled=true}. {@code LocalDemoBeanGatingTest}
 * hid that by supplying a mock engine bean.</p>
 */
@Slf4j
@Component
@ConditionalOnExpression("'${ar.cdc.infrastructure.enabled:true}' == 'true' and '${client-cdc.enabled:false}' == 'true'")
public class ClientCdcRunner {

    private final ClientCdcProperties clientCdcProperties;
    private final ExecutorService executorService;

    public ClientCdcRunner(ClientCdcProperties clientCdcProperties) {
        this.clientCdcProperties = clientCdcProperties;
        this.executorService = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "debezium-client-cdc-engine")
        );
    }

//    @PostConstruct
//    public void startDebeziumEngine() {
//        if (!clientCdcProperties.isEnabled()) {
//            log.warn("Client CDC is disabled by configuration. Skipping engine startup.");
//            return;
//        }
//
//        log.info("Starting Client CDC Debezium Engine...");
//        this.executorService.execute(this.debeziumEngine);
//        log.info("Client CDC Debezium Engine started.");
//    }

//    @PreDestroy
//    public void stopDebeziumEngine() {
//        log.info("Stopping Client CDC Debezium Engine...");
//        try {
//            this.debeziumEngine.close();
//            this.executorService.shutdown();
//            if (!this.executorService.awaitTermination(60, TimeUnit.SECONDS)) {
//                log.warn("Executor service did not terminate gracefully after 60 seconds. Forcing shutdown.");
//                this.executorService.shutdownNow();
//            }
//            log.info("Client CDC Debezium Engine stopped successfully.");
//        } catch (IOException | InterruptedException e) {
//            log.error("Error stopping Client CDC Debezium Engine", e);
//            Thread.currentThread().interrupt();
//        }
//    }
}
