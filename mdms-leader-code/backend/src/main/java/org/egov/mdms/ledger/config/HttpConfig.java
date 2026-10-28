package org.egov.mdms.ledger.config;

import java.time.Duration;

import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

@Configuration
public class HttpConfig {

    /** MDMS can be slow on large tenants; never hang forever on a dead port-forward either. */
    @Bean
    public RestClientCustomizer timeouts() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(60));
        return builder -> builder.requestFactory(requestFactory);
    }

    /** JSON pasted in the UI keeps exact numbers (0.10 stays 0.10) all the way to MDMS and Git. */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer exactDecimals() {
        return builder -> builder
                .featuresToEnable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .postConfigurer(mapper -> mapper.setNodeFactory(JsonNodeFactory.withExactBigDecimals(true)));
    }
}
