package com.repodatagraph.config

import com.repodatagraph.adapter.out.tokens.HeuristicTokenEstimator
import com.repodatagraph.adapter.out.tokens.JTokkitTokenEstimator
import com.repodatagraph.domain.port.out.TokenEstimator
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.util.ClassUtils

/**
 * Context packs (#79): their settings, and the estimator their token budgets are measured with. An
 * exact tokenizer asked for but absent from the classpath stops the application starting, rather
 * than quietly counting another way.
 */
@Configuration
@EnableConfigurationProperties(ContextPackProperties::class)
class ContextPackConfig {
    @Bean
    fun tokenEstimator(properties: ContextPackProperties): TokenEstimator =
        when (properties.tokenizer.trim().lowercase()) {
            ContextPackProperties.HEURISTIC -> HeuristicTokenEstimator()
            ContextPackProperties.CL100K -> {
                check(ClassUtils.isPresent(JTokkitTokenEstimator.ENCODINGS, javaClass.classLoader)) {
                    "contextpack.tokenizer=cl100k needs com.knuddels:jtokkit on the classpath"
                }
                JTokkitTokenEstimator()
            }
            else -> error("contextpack.tokenizer must be heuristic or cl100k, was '${properties.tokenizer}'")
        }
}
